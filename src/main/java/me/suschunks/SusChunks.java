package me.suschunks;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class SusChunks implements ModInitializer {

    // Raise these if too many chunks light up, lower them if too few do.
    private static final int REDSTONE_THRESHOLD = 20;
    private static final int AMETHYST_THRESHOLD = 5;

    private record Key(ResourceKey<Level> dimension, int x, int z) {}

    private static final class Activity {
        int redstone;
        int amethyst;

        boolean suspicious() {
            return redstone >= REDSTONE_THRESHOLD || amethyst >= AMETHYST_THRESHOLD;
        }
    }

    private static final Map<Key, Activity> ACTIVITY = new HashMap<>();
    private static final Set<UUID> VIEWERS = new HashSet<>();

    public static void record(ServerLevel level, BlockPos pos, BlockState old, BlockState now) {
        boolean redstone = now.is(Blocks.MOVING_PISTON)
                || changed(old, now, BlockStateProperties.POWERED)
                || changed(old, now, BlockStateProperties.POWER)
                || changed(old, now, BlockStateProperties.EXTENDED)
                || ((now.is(Blocks.REDSTONE_TORCH) || now.is(Blocks.REDSTONE_WALL_TORCH)
                        || now.is(Blocks.REDSTONE_LAMP)) && changed(old, now, BlockStateProperties.LIT));
        boolean amethyst = !old.is(now.getBlock())
                && (now.is(Blocks.SMALL_AMETHYST_BUD) || now.is(Blocks.MEDIUM_AMETHYST_BUD)
                        || now.is(Blocks.LARGE_AMETHYST_BUD) || now.is(Blocks.AMETHYST_CLUSTER));
        if (!redstone && !amethyst) return;

        Key key = new Key(level.dimension(), pos.getX() >> 4, pos.getZ() >> 4);
        Activity a = ACTIVITY.computeIfAbsent(key, k -> new Activity());
        if (redstone) a.redstone++;
        if (amethyst) a.amethyst++;
    }

    private static <T extends Comparable<T>> boolean changed(BlockState old, BlockState now, Property<T> p) {
        return old.is(now.getBlock()) && now.hasProperty(p) && !old.getValue(p).equals(now.getValue(p));
    }

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) ->
                dispatcher.register(Commands.literal("suschunks")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .executes(context -> toggle(context.getSource()))
                        .then(Commands.literal("reset").executes(context -> reset(context.getSource())))));

        // Redraw every 5 seconds, because block updates can wipe the red overlay.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 100 != 0) return;
            for (UUID id : VIEWERS) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) paint(player, true);
            }
        });

        // Stops data carrying over when you switch worlds.
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ACTIVITY.clear();
            VIEWERS.clear();
        });
    }

    private static int toggle(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (VIEWERS.remove(player.getUUID())) {
            paint(player, false);
            player.sendSystemMessage(Component.literal("Overlay off."));
            return 1;
        }
        VIEWERS.add(player.getUUID());
        paint(player, true);

        int found = 0;
        for (Map.Entry<Key, Activity> entry : ACTIVITY.entrySet()) {
            Key key = entry.getKey();
            Activity a = entry.getValue();
            if (!key.dimension().equals(player.level().dimension()) || !a.suspicious()) continue;
            found++;
            player.sendSystemMessage(Component.literal("Chunk at x=" + (key.x() * 16 + 8) + " z="
                    + (key.z() * 16 + 8) + " | redstone " + a.redstone + " | amethyst " + a.amethyst));
        }
        player.sendSystemMessage(Component.literal(
                found + " suspicious chunk(s). Run /suschunks again to turn off."));
        return 1;
    }

    private static int reset(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (VIEWERS.remove(player.getUUID())) paint(player, false);
        ACTIVITY.clear();
        player.sendSystemMessage(Component.literal("Activity data cleared."));
        return 1;
    }

    /** Sends fake red wool (or the real blocks again). The world is never changed. */
    private static void paint(ServerPlayer player, boolean red) {
        ServerLevel level = player.level();
        int px = player.getBlockX() >> 4;
        int pz = player.getBlockZ() >> 4;
        int range = level.getServer().getPlayerList().getViewDistance();

        for (Map.Entry<Key, Activity> entry : ACTIVITY.entrySet()) {
            Key key = entry.getKey();
            if (!key.dimension().equals(level.dimension()) || !entry.getValue().suspicious()) continue;
            if (Math.abs(key.x() - px) > range || Math.abs(key.z() - pz) > range) continue;
            if (!level.hasChunk(key.x(), key.z())) continue;

            for (int x = key.x() * 16; x < key.x() * 16 + 16; x++) {
                for (int z = key.z() * 16; z < key.z() * 16 + 16; z++) {
                    BlockPos top = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
                    player.connection.send(red
                            ? new ClientboundBlockUpdatePacket(top, Blocks.RED_WOOL.defaultBlockState())
                            : new ClientboundBlockUpdatePacket(level, top));
                }
            }
        }
    }
}
