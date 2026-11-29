package wiki.ica.xiaomiao.mcluaide.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import wiki.ica.xiaomiao.mcluaide.server.LuaBlockChangeEvents;

@Mixin(Level.class)
abstract class LevelBlockDestroyMixin {
	@WrapOperation(method = "destroyBlock", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/Level;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z"))
	private boolean mcLuaIde$attributeDestruction(Level level, BlockPos pos, BlockState state, int flags, int depth,
			Operation<Boolean> original, BlockPos destroyedPos, boolean drop, Entity breaker) {
		if (level instanceof ServerLevel serverLevel && breaker instanceof ServerPlayer player) {
			try (var action = LuaBlockChangeEvents.capturePlayer(serverLevel, player, pos, null)) {
				return original.call(level, pos, state, flags, depth);
			}
		}
		return original.call(level, pos, state, flags, depth);
	}
}
