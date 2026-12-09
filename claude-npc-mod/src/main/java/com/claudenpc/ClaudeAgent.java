package com.claudenpc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Talks to the Claude API and runs the tool-use loop. One request at a time, off the server thread. */
public class ClaudeAgent {
	private final NpcController npc;
	private final AnthropicClient client = new AnthropicClient();
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "Claude-NPC-Agent");
		t.setDaemon(true);
		return t;
	});
	/** Past turns as plain text: alternating user / assistant. */
	private final LinkedList<JsonObject> history = new LinkedList<>();

	public ClaudeAgent(NpcController npc) {
		this.npc = npc;
	}

	public void clearHistory() {
		worker.submit(history::clear);
	}

	/** Called on the server thread when a player talks to Claude. */
	public void handle(String speaker, String userText) {
		worker.submit(() -> {
			try {
				run(speaker, userText);
			} catch (Exception e) {
				ClaudeNpcMod.LOGGER.error("Claude request failed", e);
				npc.server().execute(() -> npc.say("(Something went wrong: " + e.getMessage() + ")"));
			}
		});
	}

	private void run(String speaker, String userText) throws Exception {
		ModConfig cfg = ModConfig.load();
		ClaudeNpcMod.setConfig(cfg);
		String key = cfg.effectiveApiKey();
		if (key.isEmpty()) {
			onServer(() -> {
				npc.say("I need an API key first! Put it in config/claude-npc.json (\"apiKey\") - no restart needed.");
				return null;
			});
			return;
		}

		String context = onServer(() -> npc.toolLookAround(speaker));
		String userContent = "[" + speaker + " says]: " + userText + "\n\n[Current world state]\n" + context;

		JsonArray messages = new JsonArray();
		for (JsonObject h : history) messages.add(h.deepCopy());
		JsonObject userMsg = new JsonObject();
		userMsg.addProperty("role", "user");
		userMsg.addProperty("content", userContent);
		messages.add(userMsg);

		StringBuilder allText = new StringBuilder();
		for (int round = 0; round < Math.max(1, cfg.maxToolRounds); round++) {
			JsonObject body = new JsonObject();
			body.addProperty("model", cfg.model);
			body.addProperty("max_tokens", cfg.maxTokens);
			body.addProperty("system", Prompts.system(cfg));
			body.add("tools", Tools.definitions(cfg));
			body.add("messages", messages);

			JsonObject resp = client.send(key, body);
			JsonArray content = resp.getAsJsonArray("content");
			JsonObject assistant = new JsonObject();
			assistant.addProperty("role", "assistant");
			assistant.add("content", content);
			messages.add(assistant);

			StringBuilder text = new StringBuilder();
			List<JsonObject> toolUses = new ArrayList<>();
			for (JsonElement el : content) {
				JsonObject block = el.getAsJsonObject();
				String type = block.get("type").getAsString();
				if (type.equals("text")) text.append(block.get("text").getAsString());
				if (type.equals("tool_use")) toolUses.add(block);
			}
			if (!text.toString().isBlank()) {
				String said = text.toString();
				allText.append(said).append('\n');
				onServer(() -> {
					npc.say(said);
					return null;
				});
			}
			if (toolUses.isEmpty()) break;

			JsonArray results = new JsonArray();
			for (JsonObject use : toolUses) {
				String name = use.get("name").getAsString();
				JsonObject input = use.has("input") && use.get("input").isJsonObject()
						? use.getAsJsonObject("input") : new JsonObject();
				String out;
				try {
					out = onServer(() -> Tools.execute(npc, speaker, name, input));
				} catch (Exception e) {
					out = "Tool error: " + e.getMessage();
				}
				JsonObject result = new JsonObject();
				result.addProperty("type", "tool_result");
				result.addProperty("tool_use_id", use.get("id").getAsString());
				result.addProperty("content", out == null ? "" : out);
				results.add(result);
			}
			JsonObject toolMsg = new JsonObject();
			toolMsg.addProperty("role", "user");
			toolMsg.add("content", results);
			messages.add(toolMsg);
		}

		// Remember this exchange as plain text (keeps history small and always valid).
		JsonObject hu = new JsonObject();
		hu.addProperty("role", "user");
		hu.addProperty("content", "[" + speaker + " says]: " + userText);
		JsonObject ha = new JsonObject();
		ha.addProperty("role", "assistant");
		ha.addProperty("content", allText.toString().isBlank() ? "(I did it without saying anything.)" : allText.toString().strip());
		history.add(hu);
		history.add(ha);
		while (history.size() > Math.max(0, cfg.historyTurns) * 2) history.removeFirst();
	}

	/** Runs code on the Minecraft server thread and waits for the result. */
	private <T> T onServer(Supplier<T> task) throws Exception {
		return CompletableFuture.supplyAsync(task, npc.server()).get(30, TimeUnit.SECONDS);
	}
}
