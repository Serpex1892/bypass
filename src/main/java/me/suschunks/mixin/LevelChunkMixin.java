package me.suschunks.mixin;

import me.suschunks.SusChunks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Watches block changes on the hosting side only. */
@Mixin(LevelChunk.class)
public class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void suschunks$onChange(BlockPos pos, BlockState state, int flags,
                                    CallbackInfoReturnable<BlockState> cir) {
        BlockState old = cir.getReturnValue(); // null when nothing changed
        if (old != null && ((LevelChunk) (Object) this).getLevel() instanceof ServerLevel level) {
            SusChunks.record(level, pos, old, state);
        }
    }
}
