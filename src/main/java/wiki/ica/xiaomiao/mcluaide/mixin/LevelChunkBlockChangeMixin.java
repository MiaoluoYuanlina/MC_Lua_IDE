package wiki.ica.xiaomiao.mcluaide.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import wiki.ica.xiaomiao.mcluaide.server.LuaBlockChangeEvents;

@Mixin(LevelChunk.class)
abstract class LevelChunkBlockChangeMixin {
	@Shadow public abstract Level getLevel();

	@WrapOperation(method = "setBlockState", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState mcLuaIde$onBlockStateWritten(LevelChunkSection section, int x, int y, int z,
			BlockState state, Operation<BlockState> original, BlockPos pos) {
		BlockState previous = original.call(section, x, y, z, state);
		// Observe actual writes before a neighbour update can make another write at the same position.
		if (previous != state && getLevel() instanceof ServerLevel level && level.getServer().isSameThread()) {
			LuaBlockChangeEvents.changed(level, pos, previous, state);
		}
		return previous;
	}
}
