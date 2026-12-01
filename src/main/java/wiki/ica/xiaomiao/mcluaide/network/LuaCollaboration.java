package wiki.ica.xiaomiao.mcluaide.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import wiki.ica.xiaomiao.mcluaide.McLuaIdeMod;

/** Wire types shared by the editors and the authoritative server workspace. */
public final class LuaCollaboration {
	public static final int MAX_PATH = 4096;
	public enum Kind { LUA, DATAPACK, RESOURCEPACK, HOST }

	private LuaCollaboration() { }

	public record Save(Kind kind, String base, String source) {
		public String encode() { return kind.name() + "\n" + base + "\n" + source; }

		public static Save decode(String body) {
			String[] fields = body.split("\n", 3);
			if (fields.length != 3 || !fields[1].matches("[0-9a-f]{64}")
					|| fields[2].length() > LuaProtocol.MAX_SCRIPT_CHARS)
				throw new IllegalArgumentException("协作保存请求无效");
			return new Save(Kind.valueOf(fields[0]), fields[1], fields[2]);
		}
	}

	public record State(boolean enabled) implements CustomPacketPayload {
		public static final Type<State> TYPE = new Type<>(McLuaIdeMod.id("collaboration_state"));
		public static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of(
				(buffer, value) -> buffer.writeBoolean(value.enabled), buffer -> new State(buffer.readBoolean()));
		@Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
	}

	/** Host files use their existing checked binary transfer to preserve the chosen text encoding. */
	public record Change(Kind kind, String path, String player, String source) implements CustomPacketPayload {
		public static final Type<Change> TYPE = new Type<>(McLuaIdeMod.id("collaboration_change"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Change> CODEC = StreamCodec.of(
				(buffer, value) -> {
					buffer.writeEnum(value.kind);
					buffer.writeUtf(value.path, MAX_PATH);
					buffer.writeUtf(value.player, 64);
					buffer.writeUtf(value.source, LuaProtocol.MAX_SCRIPT_CHARS);
				}, buffer -> new Change(buffer.readEnum(Kind.class), buffer.readUtf(MAX_PATH),
						buffer.readUtf(64), buffer.readUtf(LuaProtocol.MAX_SCRIPT_CHARS)));
		@Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
	}
}
