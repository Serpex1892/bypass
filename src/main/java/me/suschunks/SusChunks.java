package me.suschunks;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.math.Transformation;
import me.suschunks.mixin.BlockDisplayInvoker;
import me.suschunks.mixin.DisplayInvoker;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Properties;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class SusChunks implements ModInitializer {

    private enum Kind {
        REDSTONE("Redstone movement", 20),
        AMETHYST("Amethyst cluster growth", 5),
        SEAGRASS("Seagrass or kelp growth", 10),
        VINES("Vine growth", 10);

        final String label;
        final int base; // events needed at sensitivity 5

        Kind(String label, int base) {
            this.label = label;
            this.base = base;
        }
    }

    private static final Map<String, Block> COLOURS = Map.of(
            "red", Blocks.RED_STAINED_GLASS,
            "orange", Blocks.ORANGE_STAINED_GLASS,
            "yellow", Blocks.YELLOW_STAINED_GLASS,
            "green", Blocks.LIME_STAINED_GLASS,
            "blue", Blocks.BLUE_STAINED_GLASS,
            "purple", Blocks.PURPLE_STAINED_GLASS,
            "pink", Blocks.PINK_STAINED_GLASS,
            "white", Blocks.WHITE_STAINED_GLASS);

    private static String colour = "red";
    private static int sensitivity = 5; // 1 = strict, 10 = very sensitive

    private record Key(ResourceKey<Level> dimension, int x, int z) {}

    private static final class Activity {
        final int[] counts = new int[Kind.values().length];
        final Set<Kind> announced = EnumSet.noneOf(Kind.class);

        boolean suspicious() {
            for (Kind kind : Kind.values()) {
                if (counts[kind.ordinal()] >= threshold(kind)) return true;
            }
            return false;
        }
    }

    private static int threshold(Kind kind) {
        return Math.max(1, kind.base * (11 - sensitivity) / 6);
    }

    private static final Map<Key, Activity> ACTIVITY = new HashMap<>();
    private static final Set<UUID> VIEWERS = new HashSet<>();
    /** Holograms each viewer currently has: chunk to fake entity id. */
    private static final Map<UUID, Map<Key, Integer>> SHOWN = new HashMap<>();

    public static void record(ServerLevel level, BlockPos pos, BlockState old, BlockState now) {
        boolean redstone = now.is(Blocks.MOVING_PISTON)
                || changed(old, now, BlockStateProperties.POWERED)
                || changed(old, now, BlockStateProperties.POWER)
                || changed(old, now, BlockStateProperties.EXTENDED)
                || ((now.is(Blocks.REDSTONE_TORCH) || now.is(Blocks.REDSTONE_WALL_TORCH)
                        || now.is(Blocks.REDSTONE_LAMP)) && changed(old, now, BlockStateProperties.LIT));
        Kind kind = null;
        if (redstone) {
            kind = Kind.REDSTONE;
        } else if (!old.is(now.getBlock())) {
            if (now.is(Blocks.SMALL_AMETHYST_BUD) || now.is(Blocks.MEDIUM_AMETHYST_BUD)
                    || now.is(Blocks.LARGE_AMETHYST_BUD) || now.is(Blocks.AMETHYST_CLUSTER)) {
                kind = Kind.AMETHYST;
            } else if (now.is(Blocks.SEAGRASS) || now.is(Blocks.TALL_SEAGRASS) || now.is(Blocks.KELP)) {
                kind = Kind.SEAGRASS;
            } else if (now.is(Blocks.VINE) || now.is(Blocks.CAVE_VINES)) {
                kind = Kind.VINES;
            }
        }
        if (kind == null) return;

        Key key = new Key(level.dimension(), pos.getX() >> 4, pos.getZ() >> 4);
        Activity a = ACTIVITY.computeIfAbsent(key, k -> new Activity());
        a.counts[kind.ordinal()]++;

        if (a.counts[kind.ordinal()] >= threshold(kind) && a.announced.add(kind)) {
            Component message = Component.literal("[SusChunks] " + kind.label + " at x=" + pos.getX()
                    + " y=" + pos.getY() + " z=" + pos.getZ());
            for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
                if (allowed(player.createCommandSourceStack())) player.sendSystemMessage(message);
            }
        }
    }

    /** The person hosting the world, or an operator. Cheats are not needed for the host. */
    private static boolean allowed(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return player != null && (source.getServer().isSingleplayerOwner(player.nameAndId())
                || Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(source));
    }

    private static <T extends Comparable<T>> boolean changed(BlockState old, BlockState now, Property<T> p) {
        return old.is(now.getBlock()) && now.hasProperty(p) && !old.getValue(p).equals(now.getValue(p));
    }

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) ->
                dispatcher.register(Commands.literal("suschunks")
                        .requires(SusChunks::allowed)
                        .executes(context -> toggle(context.getSource()))
                        .then(Commands.literal("reset").executes(context -> reset(context.getSource())))
                        .then(Commands.literal("colour")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(context -> setColour(context.getSource(),
                                                StringArgumentType.getString(context, "name")))))
                        .then(Commands.literal("sensitivity")
                                .then(Commands.argument("level", IntegerArgumentType.integer(1, 10))
                                        .executes(context -> setSensitivity(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "level")))))));
        load();

        // Every 2 seconds, show holograms for newly flagged chunks.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 40 != 0) return;
            for (UUID id : VIEWERS) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) show(player);
            }
        });

        // Stops data carrying over when you switch worlds.
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ACTIVITY.clear();
            VIEWERS.clear();
            SHOWN.clear();
        });
    }

    private static int toggle(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (VIEWERS.remove(player.getUUID())) {
            hide(player);
            player.sendSystemMessage(Component.literal("Overlay off."));
            return 1;
        }
        VIEWERS.add(player.getUUID());
        show(player);

        int found = 0;
        for (Map.Entry<Key, Activity> entry : ACTIVITY.entrySet()) {
            Key key = entry.getKey();
            Activity a = entry.getValue();
            if (!key.dimension().equals(player.level().dimension()) || !a.suspicious()) continue;
            found++;
            player.sendSystemMessage(Component.literal("Chunk at x=" + (key.x() * 16 + 8) + " z="
                    + (key.z() * 16 + 8) + " | " + describe(a)));
        }
        player.sendSystemMessage(Component.literal(
                found + " suspicious chunk(s). Run /suschunks again to turn off."));
        return 1;
    }

    private static int reset(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        VIEWERS.remove(player.getUUID());
        hide(player);
        ACTIVITY.clear();
        player.sendSystemMessage(Component.literal("Activity data cleared."));
        return 1;
    }

    private static String describe(Activity a) {
        List<String> parts = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            int count = a.counts[kind.ordinal()];
            if (count >= threshold(kind)) parts.add(kind.label + " (" + count + ")");
        }
        return String.join(", ", parts);
    }

    /** Sends a flat see-through sheet over each flagged chunk, to this player only. */
    private static void show(ServerPlayer player) {
        ServerLevel level = player.level();
        Map<Key, Integer> shown = SHOWN.computeIfAbsent(player.getUUID(), id -> new HashMap<>());
        // Forget holograms from another dimension: the game drops them on travel.
        shown.keySet().removeIf(key -> !key.dimension().equals(level.dimension()));

        for (Map.Entry<Key, Activity> entry : ACTIVITY.entrySet()) {
            Key key = entry.getKey();
            if (shown.containsKey(key) || !entry.getValue().suspicious()) continue;
            if (!key.dimension().equals(level.dimension()) || !level.hasChunk(key.x(), key.z())) continue;

            int top = level.getMinY();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    top = Math.max(top, level.getHeight(Heightmap.Types.WORLD_SURFACE,
                            key.x() * 16 + x, key.z() * 16 + z));
                }
            }

            // Never added to the world, so nothing is saved.
            Display.BlockDisplay sheet = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
            sheet.setPos(key.x() * 16, top + 1, key.z() * 16);
            ((BlockDisplayInvoker) sheet).suschunks$setBlockState(COLOURS.get(colour).defaultBlockState());
            ((DisplayInvoker) sheet).suschunks$setTransformation(new Transformation(
                    new Vector3f(), new Quaternionf(), new Vector3f(16f, 0.05f, 16f), new Quaternionf()));
            ((DisplayInvoker) sheet).suschunks$setViewRange(10f);

            player.connection.send(new ClientboundAddEntityPacket(sheet.getId(), sheet.getUUID(),
                    sheet.getX(), sheet.getY(), sheet.getZ(), 0f, 0f,
                    EntityType.BLOCK_DISPLAY, 0, Vec3.ZERO, 0));
            player.connection.send(new ClientboundSetEntityDataPacket(
                    sheet.getId(), sheet.getEntityData().getNonDefaultValues()));
            shown.put(key, sheet.getId());
        }
    }

    private static void hide(ServerPlayer player) {
        Map<Key, Integer> shown = SHOWN.remove(player.getUUID());
        if (shown == null) return;
        for (int id : shown.values()) player.connection.send(new ClientboundRemoveEntitiesPacket(id));
    }

    private static int setColour(CommandSourceStack source, String name) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (!COLOURS.containsKey(name)) {
            player.sendSystemMessage(Component.literal(
                    "Colours: red, orange, yellow, green, blue, purple, pink, white"));
            return 0;
        }
        colour = name;
        return apply(player, "Colour set to " + name);
    }

    private static int setSensitivity(CommandSourceStack source, int value) throws CommandSyntaxException {
        sensitivity = value;
        return apply(source.getPlayerOrException(), "Sensitivity set to " + value);
    }

    private static int apply(ServerPlayer player, String message) {
        save();
        hide(player);
        if (VIEWERS.contains(player.getUUID())) show(player);
        player.sendSystemMessage(Component.literal(message));
        return 1;
    }

    private static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("suschunks.properties");
    }

    private static void load() {
        if (!Files.exists(configFile())) {
            save();
            return;
        }
        Properties p = new Properties();
        try (Reader reader = Files.newBufferedReader(configFile())) {
            p.load(reader);
            String c = p.getProperty("colour", "red").trim();
            if (COLOURS.containsKey(c)) colour = c;
            sensitivity = Math.clamp(Integer.parseInt(p.getProperty("sensitivity", "5").trim()), 1, 10);
        } catch (IOException | NumberFormatException e) {
            System.err.println("[SusChunks] Bad config, using defaults: " + e.getMessage());
        }
    }

    private static void save() {
        Properties p = new Properties();
        p.setProperty("colour", colour);
        p.setProperty("sensitivity", Integer.toString(sensitivity));
        try (Writer writer = Files.newBufferedWriter(configFile())) {
            p.store(writer, "SusChunks: sensitivity is 1 to 10");
        } catch (IOException e) {
            System.err.println("[SusChunks] Could not save config: " + e.getMessage());
        }
    }
}
