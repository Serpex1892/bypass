package me.suschunks.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplayInvoker {
    @Invoker("setTransformation")
    void suschunks$setTransformation(Transformation transformation);

    @Invoker("setViewRange")
    void suschunks$setViewRange(float range);
}
