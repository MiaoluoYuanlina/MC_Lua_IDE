package wiki.ica.xiaomiao.mcluaide.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import wiki.ica.xiaomiao.mcluaide.event.LuaGameEvents;
import wiki.ica.xiaomiao.mcluaide.server.LuaBlockChangeEvents;

/** Emits a server event only after BlockItem has successfully changed the world. */
@Mixin(BlockItem.class)
abstract class BlockItemMixin {
	@WrapOperation(method = "place", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/item/BlockItem;placeBlock(Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
	private boolean mcLuaIde$attributePlacement(BlockItem item, BlockPlaceContext context, BlockState state,
			Operation<Boolean> original) {
		if (context.getLevel() instanceof ServerLevel level && context.getPlayer() instanceof ServerPlayer player) {
			try (var action = LuaBlockChangeEvents.capturePlayer(level, player, context.getClickedPos(), null)) {
				return original.call(item, context, state);
			}
		}
		return original.call(item, context, state);
	}

	@WrapOperation(method = "place", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/block/Block;setPlacedBy(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V"))
	private void mcLuaIde$attributeExtraPlacement(Block block, Level level, BlockPos pos, BlockState state,
			LivingEntity placer, ItemStack stack, Operation<Void> original) {
		if (level instanceof ServerLevel serverLevel && placer instanceof ServerPlayer player) {
			try (var action = LuaBlockChangeEvents.capturePlayer(serverLevel, player, pos, block)) {
				original.call(block, level, pos, state, placer, stack);
				return;
			}
		}
		original.call(block, level, pos, state, placer, stack);
	}

	@Inject(method = "placeBlock", at = @At("RETURN"))
	private void mcLuaIde$afterBlockPlaced(BlockPlaceContext context, BlockState requestedState,
			CallbackInfoReturnable<Boolean> callback) {
		if (!callback.getReturnValueZ() || !(context.getLevel() instanceof ServerLevel level)
				|| !(context.getPlayer() instanceof ServerPlayer player)) {
			return;
		}
		BlockPos pos = context.getClickedPos().immutable();
		LuaGameEvents.BLOCK_PLACED.invoker().onBlockPlaced(
				player, level, pos, level.getBlockState(pos), context.getHand());
	}
}
