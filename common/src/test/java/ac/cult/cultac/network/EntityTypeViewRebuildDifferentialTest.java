package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * After every entityMap put, remove, type change, re-add and clear, each type view equals what a full rebuild of the
 * views gives on the same map, in contents and order, whether or not the mutation rebuilt them.
 */
class EntityTypeViewRebuildDifferentialTest {
    private static final Field TYPE_VIEWS_AT = field(CompensatedEntities.class, "typeViewsAt");
    private static final Field MUTATIONS = field(CompensatedEntities.EntityMap.class, "mutations");
    private static final Field VIEW_MUTATIONS = field(CompensatedEntities.EntityMap.class, "viewMutations");

    private static Field field(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static List<List<?>> views(CompensatedEntities entities) {
        return List.of(
                List.copyOf(entities.pushOrCollideCandidates()),
                List.copyOf(entities.boats()),
                List.copyOf(entities.camels()),
                List.copyOf(entities.poseCollisionCandidates()),
                List.copyOf(entities.unknownCollisionCandidates()),
                List.copyOf(entities.collisionOrPlayerCandidates()),
                List.copyOf(entities.fishingHooks()),
                List.copyOf(entities.ravagers()));
    }

    /** The views as the rebuild on every mutation left them: the same refresh, forced to run on this map. */
    private static List<List<?>> rebuilt(CompensatedEntities entities) throws IllegalAccessException {
        TYPE_VIEWS_AT.setInt(entities, VIEW_MUTATIONS.getInt(entities.entityMap) - 1);
        return views(entities);
    }

    private static void assertSameViews(CompensatedEntities entities, String step) throws IllegalAccessException {
        List<List<?>> kept = views(entities);
        List<List<?>> full = rebuilt(entities);
        for (int view = 0; view < full.size(); view++) {
            List<?> a = kept.get(view);
            List<?> b = full.get(view);
            assertEquals(b.size(), a.size(), step + " view " + view);
            for (int i = 0; i < a.size(); i++) assertTrue(a.get(i) == b.get(i), step + " view " + view + " @" + i);
        }
    }

    @Test
    void everyViewMatchesAFullRebuildAfterEveryStep() throws Exception {
        runStreams(true);
    }

    @Test
    void viewsReadAfterBatchesMatchAFullRebuild() throws Exception {
        runStreams(false);
    }

    private static void runStreams(boolean readEveryStep) throws Exception {
        List<Integer> types = new ArrayList<>();
        List<Integer> viewless = new ArrayList<>();
        for (EntityTypes.Type type : EntityTypes.defaults().types()) types.add(type.id());
        try (var f = new JavaTickFixture()) {
            CompensatedEntities entities = f.player.compensatedEntities;
            for (int type : types) {
                entities.addEntity(1, type, new Vec3(0, 64, 0), 0, 0, 0);
                PacketEntity probe = entities.getEntity(1);
                entities.clearEntityMap();
                assertSameViews(entities, "probe");
                if (probe != null
                        && probe.getClass() == PacketEntity.class
                        && !probe.mayPushOrCollide()
                        && !probe.isBoat()
                        && !probe.isHappyGhast()
                        && probe.type != EntityTypeIds.SHULKER) viewless.add(type);
            }
            assertTrue(!viewless.isEmpty(), "no viewless type");
            int skipped = 0;
            int viewlessRebuilds = 0;
            for (long seed = 1; seed <= 24; seed++) {
                Random random = new Random(seed);
                entities.clearEntityMap();
                List<Integer> live = new ArrayList<>();
                List<Integer> removed = new ArrayList<>();
                int target = 4;
                for (int step = 0; step < 1500; step++) {
                    if (step % 250 == 0) target = 4 + random.nextInt(140);
                    int mutationsBefore = MUTATIONS.getInt(entities.entityMap);
                    int viewBefore = VIEW_MUTATIONS.getInt(entities.entityMap);
                    boolean viewlessOp = false;
                    int op = random.nextInt(100);
                    if (op < 2) {
                        entities.clearEntityMap();
                        live.clear();
                    } else if (op < 10 && !removed.isEmpty()) {
                        int id = removed.remove(random.nextInt(removed.size()));
                        int type = pick(random, types, viewless);
                        entities.addEntity(id, type, new Vec3(random.nextInt(64), 64, random.nextInt(64)), 0, 0, 0);
                        if (entities.getEntity(id) != null && !live.contains(id)) live.add(id);
                    } else if (op < 18 && !live.isEmpty()) {
                        int id = live.get(random.nextInt(live.size()));
                        int type = pick(random, types, viewless);
                        entities.entityMap.put(id, new PacketEntity(type, id));
                    } else if (op < 22) {
                        entities.removeEntity(100_000 + random.nextInt(100));
                    } else if (live.size() < target || live.isEmpty()) {
                        int id = random.nextInt(4) == 0 ? random.nextInt(64) : 1 + random.nextInt(5000);
                        int type = pick(random, types, viewless);
                        viewlessOp = viewless.contains(type) && entities.getEntity(id) == null;
                        entities.addEntity(id, type, new Vec3(random.nextInt(64), 64, random.nextInt(64)), 0, 0, 0);
                        if (entities.getEntity(id) != null && !live.contains(id)) live.add(id);
                    } else {
                        int id = live.remove(random.nextInt(live.size()));
                        viewlessOp = entities.getEntity(id) != null && viewless.contains(entities.getEntity(id).type);
                        entities.removeEntity(id);
                        removed.add(id);
                    }
                    boolean mutated = MUTATIONS.getInt(entities.entityMap) != mutationsBefore;
                    boolean viewMutated = VIEW_MUTATIONS.getInt(entities.entityMap) != viewBefore;
                    if (viewlessOp && mutated) {
                        if (viewMutated) viewlessRebuilds++;
                        else skipped++;
                    }
                    if (readEveryStep || random.nextInt(6) == 0)
                        assertSameViews(entities, "seed " + seed + " step " + step);
                }
            }
            assertTrue(skipped > 0 && viewlessRebuilds > 0, "skipped=" + skipped + " rebuilds=" + viewlessRebuilds);
        }
    }

    private static int pick(Random random, List<Integer> types, List<Integer> viewless) {
        return random.nextBoolean()
                ? viewless.get(random.nextInt(viewless.size()))
                : types.get(random.nextInt(types.size()));
    }
}
