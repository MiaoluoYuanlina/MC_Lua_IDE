package wiki.ica.xiaomiao.mcluaide.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LuaBlockChangeEvents {
	private static final String CREATED = "blockCreated";
	private static final String DESTROYED = "blockDestroyed";
	private static final ThreadLocal<PlayerAction> PLAYER_ACTION = new ThreadLocal<>();

	private LuaBlockChangeEvents() { }

	public static PlayerAction capturePlayer(ServerLevel level, ServerPlayer player, BlockPos pos, Block adjacentPlacement) {
		var action = new PlayerAction(level, player, pos.immutable(), adjacentPlacement, PLAYER_ACTION.get());
		PLAYER_ACTION.set(action);
		return action;
	}

	public static void changed(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
		if (before.getBlock() == after.getBlock() || (before.isAir() && after.isAir())
				|| !ServerScriptManager.observesAny(CREATED, DESTROYED)) return;

		PlayerAction action = PLAYER_ACTION.get();
		ServerPlayer player = action != null && action.matches(level, pos, after)
				? action.player() : LuaBlockBreakCapture.playerAt(level, pos);
		if (!before.isAir()) emit(DESTROYED, level, pos, before, player);
		if (!after.isAir()) emit(CREATED, level, pos, after, player);
	}

	private static void emit(String type, ServerLevel level, BlockPos pos, BlockState state, ServerPlayer player) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("blockId", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
		data.put("x", pos.getX());
		data.put("y", pos.getY());
		data.put("z", pos.getZ());
		data.put("dimension", level.dimension().identifier().toString());
		if (player != null) {
			data.put("playerUuid", player.getUUID().toString());
			data.put("playerName", player.getName().getString());
		}
		ServerScriptManager.emitEvent(type, data);
	}

	public record PlayerAction(ServerLevel level, ServerPlayer player, BlockPos pos, Block adjacentPlacement,
			PlayerAction previous) implements AutoCloseable {
		private boolean matches(ServerLevel level, BlockPos pos, BlockState after) {
			// Vanilla beds and doors place their second half during Block.setPlacedBy.
			return this.level == level && (this.pos.equals(pos)
					|| (adjacentPlacement != null && after.is(adjacentPlacement) && this.pos.distManhattan(pos) == 1));
		}

		@Override
		public void close() {
			if (previous == null) PLAYER_ACTION.remove();
			else PLAYER_ACTION.set(previous);
		}
	}
}
