package ac.cult.cultac.platform.luckperms;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.manager.init.stop.StoppableInitable;
import ac.cult.cultac.manager.portal.PortalSync;
import ac.cult.cultac.manager.portal.PortalSync.Role;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.cacheddata.CachedPermissionData;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.LuckPermsEvent;
import net.luckperms.api.event.context.ContextUpdateEvent;
import net.luckperms.api.event.group.GroupDataRecalculateEvent;
import net.luckperms.api.event.group.GroupDeleteEvent;
import net.luckperms.api.event.node.NodeAddEvent;
import net.luckperms.api.event.node.NodeRemoveEvent;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import net.luckperms.api.model.PermissionHolder;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.node.types.PermissionNode;

public abstract class AbstractLuckPermsHandler implements StoppableInitable {
    private List<EventSubscription<?>> subscriptions;
    private LuckPerms luckPerms;

    protected final void register(LuckPerms luckPerms) {
        this.luckPerms = luckPerms;
        subscriptions = new ArrayList<>();
        subscriptions.add(subscribe(luckPerms, NodeAddEvent.class, this::onNodeAdd));
        subscriptions.add(subscribe(luckPerms, NodeRemoveEvent.class, this::onNodeRemove));
        subscriptions.add(subscribe(luckPerms, UserDataRecalculateEvent.class, this::onUserDataRecalculate));
        subscriptions.add(subscribe(luckPerms, GroupDataRecalculateEvent.class, this::onGroupDataRecalculate));
        subscriptions.add(subscribe(luckPerms, GroupDeleteEvent.class, this::onGroupDelete));
        subscriptions.add(subscribe(luckPerms, ContextUpdateEvent.class, this::onContextUpdate));
        CultAPI.INSTANCE.getPortalSync().offlineLookup((uuid, terms) -> portalRole(luckPerms, uuid, terms));
        CultAPI.INSTANCE.getPlayerDataManager().permissionChangesAnnounced(true);
        LogUtil.info("LuckPerms detected");
    }

    /** The stored portal role and nodes of a player who is not online, loaded on LuckPerms' own threads. */
    private static CompletableFuture<PortalSync.Offline> portalRole(
            LuckPerms luckPerms, UUID uuid, PortalSync.Terms terms) {
        UserManager users = luckPerms.getUserManager();
        return users.loadUser(uuid).thenApply(user -> {
            if (user == null) return null;
            CachedPermissionData permissions = user.getCachedData()
                    .getPermissionData(luckPerms.getContextManager().getStaticQueryOptions());
            Role role = Role.highest(node -> permissions.checkPermission(node).asBoolean());
            Set<String> held =
                    terms.held(node -> permissions.checkPermission(node).asBoolean());
            String name = user.getUsername();
            if (CultAPI.INSTANCE.getPlatformPlayerFactory().getFromUUID(uuid) == null) users.cleanupUser(user);
            return new PortalSync.Offline(name, role, held);
        });
    }

    protected final boolean isRegistered() {
        return subscriptions != null;
    }

    protected abstract <T extends LuckPermsEvent> EventSubscription<T> subscribe(
            LuckPerms luckPerms, Class<T> eventClass, Consumer<? super T> handler);

    protected abstract UUID contextSubjectUuid(ContextUpdateEvent event);

    @Override
    public void stop() {
        CultAPI.INSTANCE.getPortalSync().offlineLookup(null);
        CultAPI.INSTANCE.getPlayerDataManager().permissionChangesAnnounced(false);
        if (subscriptions == null) {
            luckPerms = null;
            return;
        }
        for (EventSubscription<?> subscription : subscriptions) {
            subscription.close();
        }
        subscriptions = null;
        luckPerms = null;
    }

    private void onNodeAdd(NodeAddEvent event) {
        onNodeMutate(event.getTarget(), event.getNode());
    }

    private void onNodeRemove(NodeRemoveEvent event) {
        onNodeMutate(event.getTarget(), event.getNode());
    }

    private void onNodeMutate(PermissionHolder target, Node node) {
        if (target instanceof User user) {
            if (shouldRefreshForNode(node)) refreshCultPlayerPermissions(user);
            return;
        }

        if (target instanceof Group group && shouldRefreshForNode(node)) {
            refreshPlayersInheritingGroup(group);
        }
    }

    private void onUserDataRecalculate(UserDataRecalculateEvent event) {
        refreshCultPlayerPermissions(event.getUser());
    }

    private void onGroupDataRecalculate(GroupDataRecalculateEvent event) {
        refreshPlayersInheritingGroup(event.getGroup());
    }

    private void onGroupDelete(GroupDeleteEvent event) {
        if (shouldRefreshHolderForNodes(event.getExistingData())) refreshTrackedPlayers();
    }

    private void onContextUpdate(ContextUpdateEvent event) {
        refreshCultPlayerPermissions(contextSubjectUuid(event));
    }

    private boolean shouldRefreshForNode(Node node) {
        if (node instanceof PermissionNode permissionNode) return isCultPermission(permissionNode);
        if (node instanceof InheritanceNode inheritanceNode)
            return inheritedGroupMayAffectCultPermissions(inheritanceNode);
        return false;
    }

    private boolean shouldRefreshHolderForNodes(Iterable<? extends Node> nodes) {
        for (Node node : nodes) {
            if (shouldRefreshForNode(node)) return true;
        }

        return false;
    }

    private static boolean isCultPermission(PermissionNode node) {
        String permission = node.getPermission().toLowerCase(Locale.ROOT);
        return permission.equals("*") || permission.equals("cult") || permission.startsWith("cult.");
    }

    private boolean inheritedGroupMayAffectCultPermissions(InheritanceNode node) {
        if (luckPerms == null) return true;
        Group group = luckPerms.getGroupManager().getGroup(node.getGroupName());
        // Refresh if the inherited group was deleted, or if that group can grant Cult permissions.
        return group == null || holderHasCultPermission(group, new LinkedHashSet<>());
    }

    private static boolean holderHasCultPermission(PermissionHolder holder, Set<String> seenGroups) {
        for (Node node : holder.getNodes()) {
            if (node instanceof PermissionNode permissionNode && isCultPermission(permissionNode)) return true;
        }

        for (Group group : holder.getInheritedGroups(holder.getQueryOptions())) {
            if (!seenGroups.add(normalizeGroupName(group))) continue;
            if (holderHasCultPermission(group, seenGroups)) return true;
        }

        return false;
    }

    private void refreshPlayersInheritingGroup(Group group) {
        LuckPerms luckPerms = this.luckPerms;
        if (luckPerms == null) return;

        String groupName = normalizeGroupName(group);
        Set<UUID> refreshed = new LinkedHashSet<>();
        for (CultPlayer player : CultAPI.INSTANCE.getPlayerDataManager().getEntries()) {
            if (player == null || player.playerUUID == null) continue;
            User user = luckPerms.getUserManager().getUser(player.playerUUID);
            if (user == null || !userInheritsGroup(user, groupName)) continue;
            if (!refreshed.add(player.playerUUID)) continue;
            refresh(player);
        }
    }

    private static void refreshTrackedPlayers() {
        Set<UUID> refreshed = new LinkedHashSet<>();
        for (CultPlayer player : CultAPI.INSTANCE.getPlayerDataManager().getEntries()) {
            if (player == null || player.playerUUID == null) continue;
            if (!refreshed.add(player.playerUUID)) continue;
            refresh(player);
        }
    }

    private static void refresh(CultPlayer player) {
        player.updatePermissions();
        CultAPI.INSTANCE.getPortalSync().permissionsChanged(player.playerUUID);
    }

    private static boolean userInheritsGroup(User user, String groupName) {
        for (Group group : user.getInheritedGroups(user.getQueryOptions())) {
            if (normalizeGroupName(group).equals(groupName)) return true;
        }

        return false;
    }

    private static String normalizeGroupName(Group group) {
        return group.getName().toLowerCase(Locale.ROOT);
    }

    private static void refreshCultPlayerPermissions(UUID uuid) {
        if (uuid == null) return;
        CultPlayer player = CultAPI.INSTANCE.getPlayerDataManager().getPlayer(uuid);
        if (player == null) return;
        refresh(player);
    }

    private static void refreshCultPlayerPermissions(User user) {
        if (user == null) return;
        refreshCultPlayerPermissions(user.getUniqueId());
    }
}
