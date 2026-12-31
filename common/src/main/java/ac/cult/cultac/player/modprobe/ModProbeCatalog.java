package ac.cult.cultac.player.modprobe;

import java.util.List;

/**
 * The translation keys the probe asks a client to resolve. A key belongs to one mod's language file, so a client that
 * resolves it has that mod's resources loaded. Several keys may name one mod.
 */
public final class ModProbeCatalog {
    private ModProbeCatalog() {}

    /** {@code key} is in the language file of the mod {@code id}, shown as {@code name}. */
    public record Entry(String id, String name, String key) {}

    /** A key every vanilla client translates, in every language. */
    public static final String VANILLA_KEY = "gui.done";

    public static final List<Entry> ENTRIES = List.of(
            new Entry("meteor-client", "Meteor Client", "key.meteor-client.open-gui"),
            new Entry("freecam", "Freecam", "key.freecam.toggle"),
            new Entry("legacy_freecam", "Freecam (Fair Play)", "key.legacy-freecam.toggle"),
            new Entry("easy-freecam", "Easy Freecam", "key.easy-freecam.toggle_freecam"),
            new Entry("cheatutils", "Cheat Utils", "key.zergatul.freecam.toggle"),
            new Entry("cheatutils", "Cheat Utils", "key.category.cheatutils.common"),
            new Entry(
                    "accurateblockplacement",
                    "Accurate Block Placement",
                    "net.clayborn.accurateblockplacement.togglevanillaplacement"),
            new Entry("invmove", "InvMove", "key.invmove.category.movement.keys.desc"),
            new Entry("cameratweaks", "Camera Tweaks", "cameratweaks.freecam.camera.saved"),
            new Entry("camenh", "Camera Enhancements", "camenh.config.title"),
            new Entry("freelook", "Freelook", "key.category.freelook.freelook"),
            new Entry("inventoryhud", "Inventory HUD", "gui.config.inventoryhud.title"),
            new Entry("inventoryprofilesnext", "Inventory Profiles Next", "inventoryprofiles.gui.config.title"),
            new Entry("clientsort", "Client Sort", "key.category.clientsort.main"),
            new Entry("itemscroller", "Item Scroller", "itemscroller.config.generic.name.debugMessages"),
            new Entry("xray", "X-Ray", "xray.config.toggle"),
            new Entry("xrayentity", "Entity X-Ray", "command.xrayentity.xray.description"),
            new Entry("re-entity-outliner", "Re:Entity Outliner", "key.category.re-entity-outliner.title"),
            new Entry("chestesp", "ChestESP", "key.chestesp.toggle"),
            new Entry("cheststealer", "Chest Stealer", "key.cheststealer.toggle"),
            new Entry("elytra-chestplate-swapper", "Elytra/Chestplate Swapper", "key.ecs.swap"),
            new Entry("autoswitch", "AutoSwitch", "key.autoswitch.toggle"),
            new Entry("autototem", "Auto Totem", "key.autototem.toggle"),
            new Entry("potionrestock", "Automatic Potion Restocker", "key.potionrestock.toggle_overlay"),
            new Entry("hoplite-health-indicator", "Health Indicators", "key.hoplite-health-indicator.toggle"),
            new Entry("vivecraft", "Vivecraft", "vivecraft.messages.heightset"),
            new Entry("clearviews", "Clearviews", "clearviews.example.description"),
            new Entry("cat_eyes", "Cat Eyes", "key.cat_eyes.toggle"),
            new Entry("cat_vision", "CatVision", "key.cat_vision.toggle_client_night_vision"),
            new Entry("visibleinvisible", "Visible Invisible", "category.visibleinvisible"),
            new Entry("madxray", "Mad Xray", "key.categories.madxray"),
            new Entry("litematica", "Litematica", "litematica.hotkeys.category.generic"),
            new Entry("litematica", "Litematica", "litematica.hotkeys.category.generic_hotkeys"),
            new Entry("meteor-client", "Meteor Client", "key.category.meteor-client.meteor-client"),
            new Entry("wurst", "Wurst", "key.wurst.zoom"),
            new Entry("freecam", "Freecam", "key.category.freecam.controls"),
            new Entry("tweakeroo", "Tweakeroo", "tweakeroo.hotkeys.category.generic_hotkeys"),
            new Entry("minihud", "MiniHUD", "minihud.gui.title.shape_import"),
            new Entry("itemscroller", "Item Scroller", "itemscroller.hotkeys.category.hotkeys"),
            new Entry(
                    "accurateblockplacement",
                    "Accurate Block Placement",
                    "key.accurateblockplacement.togglevanillaplacement"),
            new Entry("vivecraft", "Vivecraft", "vivecraft.key.category.keyboard"),
            new Entry("chestesp", "ChestESP", "key.category.chestesp.chestesp"),
            new Entry("bedrockify", "BedrockIfy", "key.category.bedrockify.bedrockify"),
            new Entry("healthindicators", "Health Indicators", "key.categories.healthindicators.main"),
            new Entry("midnightcontrols", "MidnightControls", "key.category.midnightcontrols.keybinds"),
            new Entry("syncac", "SyncAC", "text.autoconfig.syncac.title"),
            new Entry("dokkos-hotbar-optimizer", "Dokko's Hotbar Optimizer", "setting.dho.enabled"),
            new Entry("elytraswapper", "Elytra Swapper", "category.elytraswapper"),
            new Entry("invmove", "InvMove", "key.invmove.category.movement"),
            new Entry("moremousetweaks", "More Mouse Tweaks", "option.moremousetweaks.dropKey"),
            new Entry("replaymod", "ReplayMod", "replaymod.title"),
            new Entry("appleskin", "AppleSkin", "text.autoconfig.appleskin.title"),
            new Entry("sodium", "Sodium", "sodium.options.pages.quality"),
            new Entry("iris", "Iris Shaders", "iris.keybind.toggleShaders"));
}
