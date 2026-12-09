package com.claudenpc;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Claude's body in the world: a vanilla Mannequin entity that this class moves around,
 * plus all the world actions the AI can take. Everything here runs on the server thread.
 */
public class NpcController {
	public static final String TAG = "claude_npc";

	private enum Mode { IDLE, FOLLOW, GOTO }

	private MinecraftServer server;
	private UUID npcUuid;
	private String spawnTag;

	private Mode mode = Mode.IDLE;
	private String followName;
	private Vec3 gotoTarget;

	private final Deque<String> buildQueue = new ArrayDeque<>();
	private String buildDoneMessage;
	private int buildTotal;
	private int buildCooldown;
	private String heldBlock = "";
	private int tickCounter;

	// ------------------------------------------------------------------ lifecycle

	public void setServer(MinecraftServer server) {
		this.server = server;
		loadState();
	}

	public MinecraftServer server() {
		return server;
	}

	private Path statePath() {
		return ModConfig.path().resolveSibling("claude-npc-state.json");
	}

	private void loadState() {
		try {
			if (Files.exists(statePath())) {
				JsonObject o = new Gson().fromJson(Files.readString(statePath(), StandardCharsets.UTF_8), JsonObject.class);
				npcUuid = UUID.fromString(o.get("uuid").getAsString());
				spawnTag = o.get("tag").getAsString();
			}
		} catch (Exception e) {
			npcUuid = null;
			spawnTag = null;
		}
	}

	private void saveState() {
		try {
			JsonObject o = new JsonObject();
			o.addProperty("uuid", npcUuid.toString());
			o.addProperty("tag", spawnTag);
			Files.writeString(statePath(), o.toString(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			ClaudeNpcMod.LOGGER.warn("Could not save NPC state: {}", e.toString());
		}
	}

	// ------------------------------------------------------------------ finding / spawning the body

	public Entity findNpc() {
		if (server == null || npcUuid == null) return null;
		for (ServerLevel level : server.getAllLevels()) {
			Entity e = level.getEntity(npcUuid);
			if (e != null && e.isAlive()) return e;
		}
		return null;
	}

	/** Makes sure Claude's body exists near the given player. Returns true if it was (re)spawned. */
	public boolean ensureSpawnedNear(ServerPlayer player) {
		Entity npc = findNpc();
		if (npc != null) {
			if (npc.level() != player.level() || npc.position().distanceTo(player.position()) > 64) {
				teleportNear(npc, player);
			}
			return false;
		}
		spawnNear(player);
		return true;
	}

	private void spawnNear(ServerPlayer player) {
		ServerLevel level = (ServerLevel) player.level();
		quiet(level, null, "kill @e[tag=" + TAG + "]");

		npcUuid = UUID.randomUUID();
		spawnTag = "cnpc_" + npcUuid.toString().substring(0, 8);
		saveState();

		ModConfig cfg = ClaudeNpcMod.config();
		Vec3 spot = standSpotNear(level, player.getX() + 1.5, player.getY(), player.getZ() + 1.5);
		long msb = npcUuid.getMostSignificantBits();
		long lsb = npcUuid.getLeastSignificantBits();
		String uuidNbt = "[I;" + (int) (msb >> 32) + "," + (int) msb + "," + (int) (lsb >> 32) + "," + (int) lsb + "]";
		String name = escape(cfg.npcName);
		StringBuilder nbt = new StringBuilder("{UUID:").append(uuidNbt)
				.append(",CustomName:\"").append(name).append("\"")
				.append(",CustomNameVisible:1b,Invulnerable:1b")
				.append(",Tags:[\"").append(TAG).append("\",\"").append(spawnTag).append("\"]")
				.append(",description:\"AI\"");
		if (cfg.skinPlayerName != null && !cfg.skinPlayerName.isBlank()) {
			nbt.append(",profile:{name:\"").append(escape(cfg.skinPlayerName.trim())).append("\"}");
		}
		nbt.append("}");
		quiet(level, null, String.format(Locale.ROOT, "summon minecraft:mannequin %.2f %.2f %.2f %s",
				spot.x, spot.y, spot.z, nbt));
		mode = Mode.FOLLOW;
		followName = player.getName().getString();
	}

	public void despawn() {
		if (server == null) return;
		quiet(server.overworld(), null, "kill @e[tag=" + TAG + "]");
		buildQueue.clear();
		mode = Mode.IDLE;
	}

	private void teleportNear(Entity npc, ServerPlayer player) {
		ServerLevel level = (ServerLevel) player.level();
		Vec3 spot = standSpotNear(level, player.getX() + 1.5, player.getY(), player.getZ() + 1.5);
		// "execute in" is not needed: the command source is placed in the player's level.
		quiet(level, null, String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", npcUuid, spot.x, spot.y, spot.z));
	}

	// ------------------------------------------------------------------ tick: movement + building

	public void tick() {
		if (server == null || npcUuid == null) return;
		tickCounter++;
		if (tickCounter % 100 == 0 && spawnTag != null) {
			// Clean up stale copies (e.g. an old body in a chunk that just loaded).
			quiet(server.overworld(), null, "kill @e[tag=" + TAG + ",tag=!" + spawnTag + "]");
		}
		Entity npc = findNpc();
		if (npc == null) return;
		ServerLevel level = (ServerLevel) npc.level();

		if (!buildQueue.isEmpty()) {
			tickBuild(npc, level);
			return;
		}

		switch (mode) {
			case FOLLOW -> {
				ServerPlayer p = followName == null ? null : server.getPlayerList().getPlayerByName(followName);
				if (p == null) {
					mode = Mode.IDLE;
					return;
				}
				if (p.level() != level || p.position().distanceTo(npc.position()) > 40) {
					teleportNear(npc, p);
					return;
				}
				double d = horizontalDist(npc.position(), p.position());
				if (d > 3.0) {
					stepToward(npc, level, p.position(), 0.28);
				} else if (tickCounter % 10 == 0) {
					lookAt(level, p);
				}
			}
			case GOTO -> {
				if (gotoTarget == null) {
					mode = Mode.IDLE;
					return;
				}
				if (horizontalDist(npc.position(), gotoTarget) < 0.5 && Math.abs(npc.getY() - gotoTarget.y) < 1.5) {
					mode = Mode.IDLE;
				} else {
					stepToward(npc, level, gotoTarget, 0.25);
				}
			}
			case IDLE -> {
				if (tickCounter % 20 == 0) {
					ServerPlayer nearest = nearestPlayer(npc, 10);
					if (nearest != null) lookAt(level, nearest);
				}
			}
		}
	}

	private void tickBuild(Entity npc, ServerLevel level) {
		String cmd = buildQueue.peekFirst();
		double[] at = commandCenter(cmd);
		if (at != null) {
			Vec3 target = new Vec3(at[0] + 0.5, at[1], at[2] + 0.5);
			double d = horizontalDist(npc.position(), target);
			if (d > 5.0) {
				stepToward(npc, level, target, 0.35);
				return;
			}
		}
		if (buildCooldown > 0) {
			buildCooldown--;
			return;
		}
		buildQueue.pollFirst();
		String block = commandBlock(cmd);
		if (block != null && !block.equals(heldBlock)) {
			heldBlock = block;
			quiet(level, null, "item replace entity " + npcUuid + " weapon.mainhand with " + block);
		}
		if (at != null) {
			quiet(level, null, String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f facing %.2f %.2f %.2f",
					npcUuid, npc.getX(), npc.getY(), npc.getZ(), at[0] + 0.5, at[1] + 0.5, at[2] + 0.5));
		}
		quiet(level, npc.position(), cmd);
		if (npc instanceof LivingEntity living) {
			living.swing(InteractionHand.MAIN_HAND);
		}
		quiet(level, npc.position(), String.format(Locale.ROOT,
				"playsound minecraft:block.wood.place block @a %.1f %.1f %.1f 0.6 1",
				npc.getX(), npc.getY(), npc.getZ()));
		buildCooldown = Math.max(0, ClaudeNpcMod.config().ticksPerBuildStep);

		if (buildQueue.isEmpty()) {
			quiet(level, null, "item replace entity " + npcUuid + " weapon.mainhand with minecraft:air");
			heldBlock = "";
			if (buildDoneMessage != null && !buildDoneMessage.isBlank()) say(buildDoneMessage);
			buildDoneMessage = null;
		}
	}

	/** Moves one small step toward target, walking on the ground, stepping up blocks, or flying when it has to. */
	private void stepToward(Entity npc, ServerLevel level, Vec3 target, double speed) {
		double x = npc.getX(), y = npc.getY(), z = npc.getZ();
		double dx = target.x - x, dz = target.z - z;
		double d = Math.sqrt(dx * dx + dz * dz);
		double nx = d <= speed ? target.x : x + dx / d * speed;
		double nz = d <= speed ? target.z : z + dz / d * speed;
		double ny;
		Integer ground = groundY(level, nx, nz, y);
		if (d < 1.5 && Math.abs(target.y - y) > 1.0) {
			ny = y + clamp(target.y - y, -0.4, 0.4); // reach a target above/below (e.g. a roof)
		} else if (ground != null && ground - y <= 1.2 && ground - y >= -0.6) {
			ny = ground; // normal walking / stepping up a block
		} else if (ground != null && ground < y) {
			ny = Math.max(ground, y - 0.6); // going down
		} else {
			ny = y + 0.4; // wall or no ground: float up and over
		}
		String cmd = String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f facing %.3f %.3f %.3f",
				npcUuid, nx, ny, nz, target.x, ny + 1.5, target.z);
		if (d < 0.05) cmd = String.format(Locale.ROOT, "tp %s %.3f %.3f %.3f", npcUuid, nx, ny, nz);
		quiet(level, null, cmd);
	}

	private void lookAt(ServerLevel level, ServerPlayer p) {
		quiet(level, null, "execute as " + npcUuid + " at @s run tp @s ~ ~ ~ facing entity "
				+ p.getName().getString() + " eyes");
	}

	// ------------------------------------------------------------------ tools (called by the AI)

	public String toolLookAround(String speakerName) {
		StringBuilder sb = new StringBuilder();
		Entity npc = findNpc();
		if (npc == null) {
			sb.append("Your body is not currently loaded in the world.\n");
		} else {
			sb.append("You (").append(ClaudeNpcMod.config().npcName).append(") are at ")
					.append(fmt(npc.position())).append(" in ").append(dim((ServerLevel) npc.level()))
					.append(". Mode: ").append(mode)
					.append(mode == Mode.FOLLOW ? " (" + followName + ")" : "")
					.append(". Build steps queued: ").append(buildQueue.size()).append('\n');
		}
		sb.append("Players online:\n");
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			BlockPos below = p.blockPosition().below();
			sb.append("- ").append(p.getName().getString())
					.append(p.getName().getString().equals(speakerName) ? " (talking to you)" : "")
					.append(": at ").append(fmt(p.position()))
					.append(" in ").append(dim((ServerLevel) p.level()))
					.append(", facing ").append(p.getDirection().toString().toLowerCase(Locale.ROOT))
					.append(", health ").append(Math.round(p.getHealth())).append("/20")
					.append(", standing on ").append(blockId(p.level().getBlockState(below)))
					.append('\n');
		}
		return sb.toString();
	}

	/** Height map around a point: the Y of the first walkable surface in each column, plus surface block types. */
	public String toolTerrain(int cx, int cy, int cz, int radius) {
		radius = Math.max(1, Math.min(radius, 12));
		ServerLevel level = levelForTools();
		StringBuilder sb = new StringBuilder();
		sb.append("Surface Y (the Y you would stand at = top solid block + 1) for x=")
				.append(cx - radius).append("..").append(cx + radius)
				.append(" (left to right), each row is one z from ").append(cz - radius).append(" to ").append(cz + radius).append(":\n");
		Map<String, Integer> surface = new TreeMap<>();
		for (int z = cz - radius; z <= cz + radius; z++) {
			sb.append("z=").append(z).append(":");
			for (int x = cx - radius; x <= cx + radius; x++) {
				int top = Integer.MIN_VALUE;
				for (int y = cy + 24; y >= cy - 24; y--) {
					BlockPos pos = new BlockPos(x, y, z);
					BlockState st = level.getBlockState(pos);
					if (!st.isAir() && (isSolid(level, pos) || !st.getFluidState().isEmpty())) {
						top = y;
						surface.merge(blockId(st), 1, Integer::sum);
						break;
					}
				}
				sb.append(' ').append(top == Integer.MIN_VALUE ? "?" : String.valueOf(top + 1));
			}
			sb.append('\n');
		}
		sb.append("Surface blocks: ").append(surface).append('\n');
		return sb.toString();
	}

	/** Lists all non-air blocks in a box (max 4096 blocks). */
	public String toolGetBlocks(int x1, int y1, int z1, int x2, int y2, int z2) {
		int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
		long vol = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
		if (vol > 4096) return "Box too big (" + vol + " blocks). Max is 4096, e.g. 16x16x16.";
		ServerLevel level = levelForTools();
		Map<String, StringBuilder> byType = new TreeMap<>();
		int count = 0;
		for (int y = minY; y <= maxY; y++)
			for (int z = minZ; z <= maxZ; z++)
				for (int x = minX; x <= maxX; x++) {
					BlockState st = level.getBlockState(new BlockPos(x, y, z));
					if (st.isAir()) continue;
					count++;
					if (count > 1500) continue;
					byType.computeIfAbsent(blockId(st), k -> new StringBuilder())
							.append(" (").append(x).append(',').append(y).append(',').append(z).append(')');
				}
		if (count == 0) return "All air.";
		StringBuilder sb = new StringBuilder(count + " non-air blocks" + (count > 1500 ? " (only first 1500 listed)" : "") + ":\n");
		byType.forEach((k, v) -> sb.append(k).append(':').append(v).append('\n'));
		return sb.toString();
	}

	public String toolMoveTo(double x, double y, double z) {
		gotoTarget = new Vec3(x, y, z);
		mode = Mode.GOTO;
		return "Walking to " + fmt(gotoTarget) + ".";
	}

	public String toolFollow(String playerName) {
		ServerPlayer p = server.getPlayerList().getPlayerByName(playerName);
		if (p == null) return "No player named " + playerName + " is online.";
		followName = p.getName().getString();
		mode = Mode.FOLLOW;
		return "Now following " + followName + ".";
	}

	public String toolStay() {
		mode = Mode.IDLE;
		return "Staying here.";
	}

	public String toolBuild(List<String> commands, String doneMessage) {
		int added = 0;
		StringBuilder rejected = new StringBuilder();
		for (String raw : commands) {
			String c = raw.trim();
			if (c.startsWith("/")) c = c.substring(1);
			if (c.isEmpty()) continue;
			String first = c.split("\\s+")[0].toLowerCase(Locale.ROOT);
			if (!(first.equals("fill") || first.equals("setblock") || first.equals("clone") || first.equals("summon"))) {
				rejected.append("\n  not a build command: ").append(c);
				continue;
			}
			if (c.contains("~") || c.contains("^")) {
				rejected.append("\n  uses relative coordinates (use absolute numbers): ").append(c);
				continue;
			}
			buildQueue.addLast(c);
			added++;
		}
		buildTotal = buildQueue.size();
		buildDoneMessage = doneMessage;
		double secs = buildTotal * (ClaudeNpcMod.config().ticksPerBuildStep + 1) / 20.0;
		return "Queued " + added + " build steps (" + buildTotal + " total in queue, about "
				+ Math.round(secs) + "+ seconds). You will walk over and build them one by one."
				+ (rejected.length() > 0 ? "\nRejected:" + rejected : "");
	}

	public String toolCancelBuild() {
		int n = buildQueue.size();
		buildQueue.clear();
		buildDoneMessage = null;
		return "Cancelled " + n + " remaining build steps.";
	}

	public String toolRunCommand(String command) {
		ModConfig cfg = ClaudeNpcMod.config();
		if (!cfg.allowCommands) return "Commands are disabled in the config.";
		String c = command.trim();
		if (c.startsWith("/")) c = c.substring(1);
		String blocked = findBlocked(c, cfg.blockedCommands);
		if (blocked != null) return "The command '" + blocked + "' is not allowed.";
		Entity npc = findNpc();
		ServerLevel level = npc != null ? (ServerLevel) npc.level() : levelForTools();
		String out = captured(level, npc != null ? npc.position() : null, c);
		return out.isBlank() ? "Command ran (no output)." : out;
	}

	public void say(String text) {
		if (server == null || text == null) return;
		String name = ClaudeNpcMod.config().npcName;
		for (String line : text.strip().split("\n")) {
			line = line.strip();
			if (line.isEmpty()) continue;
			while (line.length() > 240) {
				broadcast(name, line.substring(0, 240));
				line = line.substring(240);
			}
			broadcast(name, line);
		}
	}

	private void broadcast(String name, String line) {
		Component msg = Component.literal("<").append(Component.literal(name).withStyle(ChatFormatting.GOLD))
				.append(Component.literal("> " + line));
		server.getPlayerList().broadcastSystemMessage(msg, false);
	}

	// ------------------------------------------------------------------ command helpers

	/** Runs a command silently as the server. */
	private void quiet(ServerLevel level, Vec3 pos, String command) {
		CommandSourceStack src = server.createCommandSourceStack().withSuppressedOutput().withLevel(level);
		if (pos != null) src = src.withPosition(pos);
		try {
			server.getCommands().performPrefixedCommand(src, command);
		} catch (Exception e) {
			ClaudeNpcMod.LOGGER.debug("Command failed: {} ({})", command, e.toString());
		}
	}

	/** Runs a command as the server and returns what it printed (success and error messages). */
	private String captured(ServerLevel level, Vec3 pos, String command) {
		StringBuilder out = new StringBuilder();
		CommandSource capture = new CommandSource() {
			@Override
			public void sendSystemMessage(Component message) {
				out.append(message.getString()).append('\n');
			}

			@Override
			public boolean acceptsSuccess() {
				return true;
			}

			@Override
			public boolean acceptsFailure() {
				return true;
			}

			@Override
			public boolean shouldInformAdmins() {
				return false;
			}
		};
		CommandSourceStack src = server.createCommandSourceStack().withSource(capture).withLevel(level);
		if (pos != null) src = src.withPosition(pos);
		try {
			server.getCommands().performPrefixedCommand(src, command);
		} catch (Exception e) {
			out.append("Error: ").append(e.getMessage());
		}
		String s = out.toString();
		return s.length() > 4000 ? s.substring(0, 4000) + "..." : s;
	}

	static String findBlocked(String command, List<String> blockedList) {
		String[] tokens = command.toLowerCase(Locale.ROOT).trim().split("\\s+");
		for (int i = 0; i < tokens.length; i++) {
			boolean isCommandPosition = i == 0 || tokens[i - 1].equals("run");
			if (!isCommandPosition) continue;
			String t = tokens[i].startsWith("/") ? tokens[i].substring(1) : tokens[i];
			if (t.startsWith("minecraft:")) t = t.substring("minecraft:".length());
			for (String b : blockedList) {
				if (t.equals(b.toLowerCase(Locale.ROOT))) return b;
			}
		}
		return null;
	}

	/** The center of the area a fill/setblock/clone command changes, used to walk the NPC there. */
	static double[] commandCenter(String cmd) {
		String[] t = cmd.trim().split("\\s+");
		try {
			String c = t[0].toLowerCase(Locale.ROOT);
			if ((c.equals("setblock") || c.equals("summon")) && t.length >= 4) {
				int o = c.equals("summon") ? 2 : 1;
				return new double[]{Double.parseDouble(t[o]), Double.parseDouble(t[o + 1]), Double.parseDouble(t[o + 2])};
			}
			if (c.equals("fill") && t.length >= 7) {
				return new double[]{
						(Double.parseDouble(t[1]) + Double.parseDouble(t[4])) / 2,
						Math.min(Double.parseDouble(t[2]), Double.parseDouble(t[5])),
						(Double.parseDouble(t[3]) + Double.parseDouble(t[6])) / 2};
			}
			if (c.equals("clone") && t.length >= 10) {
				return new double[]{Double.parseDouble(t[7]), Double.parseDouble(t[8]), Double.parseDouble(t[9])};
			}
		} catch (NumberFormatException ignored) {
		}
		return null;
	}

	/** The block a fill/setblock command places, so the NPC can hold it. */
	static String commandBlock(String cmd) {
		String[] t = cmd.trim().split("\\s+");
		String c = t[0].toLowerCase(Locale.ROOT);
		String b = null;
		if (c.equals("setblock") && t.length >= 5) b = t[4];
		if (c.equals("fill") && t.length >= 8) b = t[7];
		if (b == null) return null;
		int cut = b.length();
		for (char ch : new char[]{'[', '{'}) {
			int i = b.indexOf(ch);
			if (i >= 0) cut = Math.min(cut, i);
		}
		b = b.substring(0, cut);
		if (b.endsWith("air") || b.contains("wall_") || b.endsWith("water") || b.endsWith("lava")) return null;
		return b.contains(":") ? b : "minecraft:" + b;
	}

	// ------------------------------------------------------------------ world helpers

	private ServerLevel levelForTools() {
		Entity npc = findNpc();
		return npc != null ? (ServerLevel) npc.level() : server.overworld();
	}

	private static boolean isSolid(ServerLevel level, BlockPos pos) {
		return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/** Y to stand at in this column near aroundY (feet position), or null if none found. */
	private static Integer groundY(ServerLevel level, double x, double z, double aroundY) {
		int bx = (int) Math.floor(x), bz = (int) Math.floor(z), by = (int) Math.floor(aroundY + 0.01);
		for (int dy = 3; dy >= -8; dy--) {
			int y = by + dy;
			if (isSolid(level, new BlockPos(bx, y - 1, bz))
					&& !isSolid(level, new BlockPos(bx, y, bz))
					&& !isSolid(level, new BlockPos(bx, y + 1, bz))) {
				return y;
			}
		}
		return null;
	}

	private static Vec3 standSpotNear(ServerLevel level, double x, double y, double z) {
		Integer g = groundY(level, x, z, y);
		return new Vec3(Math.floor(x) + 0.5, g != null ? g : y, Math.floor(z) + 0.5);
	}

	private ServerPlayer nearestPlayer(Entity npc, double maxDist) {
		ServerPlayer best = null;
		double bestD = maxDist;
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (p.level() != npc.level()) continue;
			double d = p.position().distanceTo(npc.position());
			if (d < bestD) {
				bestD = d;
				best = p;
			}
		}
		return best;
	}

	static String blockId(BlockState st) {
		return String.valueOf(BuiltInRegistries.BLOCK.getKey(st.getBlock()));
	}

	static String dim(ServerLevel level) {
		String s = String.valueOf(level.dimension());
		int i = s.lastIndexOf(" / ");
		if (i >= 0) s = s.substring(i + 3);
		if (s.endsWith("]")) s = s.substring(0, s.length() - 1);
		return s;
	}

	static String fmt(Vec3 v) {
		return String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", v.x, v.y, v.z);
	}

	private static double horizontalDist(Vec3 a, Vec3 b) {
		double dx = a.x - b.x, dz = a.z - b.z;
		return Math.sqrt(dx * dx + dz * dz);
	}

	private static double clamp(double v, double lo, double hi) {
		return Math.max(lo, Math.min(hi, v));
	}

	private static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\"", "\\\"");
	}
}
