package com.claudenpc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Tool definitions sent to Claude, and dispatch of tool calls to the NPC controller. */
public final class Tools {
	private Tools() {
	}

	public static JsonArray definitions(ModConfig cfg) {
		JsonArray tools = new JsonArray();
		tools.add(tool("look_around", "Get the current positions, facing and health of all players, and your own position and state.",
				schema()));
		tools.add(tool("follow_player", "Walk with a player and keep following them until told otherwise.",
				schema(str("player", "Exact player name"))));
		tools.add(tool("move_to", "Walk to a position and stay there.",
				schema(num("x", "X"), num("y", "Y (feet level)"), num("z", "Z"))));
		tools.add(tool("stay", "Stop moving and stay where you are.", schema()));
		tools.add(tool("get_terrain", "Height map of the ground around a point (radius up to 12). Use before building.",
				schema(integer("x", "center X"), integer("y", "approximate Y, e.g. the player's Y"), integer("z", "center Z"),
						integer("radius", "1-12, default 8"))));
		tools.add(tool("get_blocks", "List all non-air blocks in a box (max 4096 blocks, e.g. 16x16x16).",
				schema(integer("x1", ""), integer("y1", ""), integer("z1", ""),
						integer("x2", ""), integer("y2", ""), integer("z2", ""))));

		JsonObject buildSchema = schema(str("done_message", "Short chat message to say when the build is finished, in the player's language"));
		JsonObject cmds = new JsonObject();
		cmds.addProperty("type", "array");
		cmds.addProperty("description", "fill / setblock / clone / summon commands with absolute whole-number coordinates, in build order, without the leading slash");
		JsonObject item = new JsonObject();
		item.addProperty("type", "string");
		cmds.add("items", item);
		buildSchema.getAsJsonObject("properties").add("commands", cmds);
		buildSchema.getAsJsonArray("required").add("commands");
		tools.add(tool("build", "Queue a building job. You walk to each spot and place the blocks step by step so players can watch.", buildSchema));
		tools.add(tool("cancel_build", "Stop the current building job.", schema()));

		if (cfg.allowCommands) {
			tools.add(tool("run_command", "Run any Minecraft server command immediately (as an operator) and get its output. "
					+ "Without the leading slash. Relative ~ coordinates are relative to your own body.",
					schema(str("command", "The command, e.g. 'give Steve minecraft:diamond 3' or 'time set day'"))));
		}
		tools.add(tool("say", "Send a chat message right away (for updates during a longer task).",
				schema(str("message", "The message"))));
		return tools;
	}

	public static String execute(NpcController npc, String speaker, String name, JsonObject in) {
		return switch (name) {
			case "look_around" -> npc.toolLookAround(speaker);
			case "follow_player" -> npc.toolFollow(getStr(in, "player", speaker));
			case "move_to" -> npc.toolMoveTo(getNum(in, "x"), getNum(in, "y"), getNum(in, "z"));
			case "stay" -> npc.toolStay();
			case "get_terrain" -> npc.toolTerrain((int) Math.floor(getNum(in, "x")), (int) Math.floor(getNum(in, "y")),
					(int) Math.floor(getNum(in, "z")), in.has("radius") ? (int) getNum(in, "radius") : 8);
			case "get_blocks" -> npc.toolGetBlocks((int) getNum(in, "x1"), (int) getNum(in, "y1"), (int) getNum(in, "z1"),
					(int) getNum(in, "x2"), (int) getNum(in, "y2"), (int) getNum(in, "z2"));
			case "build" -> {
				List<String> list = new ArrayList<>();
				if (in.has("commands") && in.get("commands").isJsonArray()) {
					for (JsonElement e : in.getAsJsonArray("commands")) list.add(e.getAsString());
				}
				yield npc.toolBuild(list, getStr(in, "done_message", ""));
			}
			case "cancel_build" -> npc.toolCancelBuild();
			case "run_command" -> npc.toolRunCommand(getStr(in, "command", ""));
			case "say" -> {
				npc.say(getStr(in, "message", ""));
				yield "Said.";
			}
			default -> "Unknown tool: " + name;
		};
	}

	// ---- JSON schema helpers

	private static JsonObject tool(String name, String description, JsonObject schema) {
		JsonObject t = new JsonObject();
		t.addProperty("name", name);
		t.addProperty("description", description);
		t.add("input_schema", schema);
		return t;
	}

	private static JsonObject schema(JsonObject... props) {
		JsonObject s = new JsonObject();
		s.addProperty("type", "object");
		JsonObject p = new JsonObject();
		JsonArray required = new JsonArray();
		for (JsonObject prop : props) {
			String n = prop.remove("_name").getAsString();
			boolean optional = prop.has("_optional");
			prop.remove("_optional");
			p.add(n, prop);
			if (!optional) required.add(n);
		}
		s.add("properties", p);
		s.add("required", required);
		return s;
	}

	private static JsonObject prop(String name, String type, String description) {
		JsonObject o = new JsonObject();
		o.addProperty("_name", name);
		o.addProperty("type", type);
		if (!description.isEmpty()) o.addProperty("description", description);
		if (description.contains("default")) o.addProperty("_optional", true);
		return o;
	}

	private static JsonObject str(String n, String d) {
		return prop(n, "string", d);
	}

	private static JsonObject num(String n, String d) {
		return prop(n, "number", d);
	}

	private static JsonObject integer(String n, String d) {
		return prop(n, "integer", d);
	}

	private static String getStr(JsonObject o, String key, String def) {
		return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : def;
	}

	private static double getNum(JsonObject o, String key) {
		if (!o.has(key)) throw new IllegalArgumentException("missing '" + key + "'");
		return o.get(key).getAsDouble();
	}
}
