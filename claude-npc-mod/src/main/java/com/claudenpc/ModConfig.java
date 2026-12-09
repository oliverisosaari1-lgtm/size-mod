package com.claudenpc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Settings stored in config/claude-npc.json. Re-read before every request, so edits apply without a restart. */
public class ModConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	/** Your Anthropic API key (console.anthropic.com). Can also be set with the ANTHROPIC_API_KEY environment variable. */
	public String apiKey = "";
	/** Model to use. Sonnet is a good balance of speed and smarts; Haiku is cheaper and faster. */
	public String model = "claude-sonnet-5-5";
	public int maxTokens = 8000;
	/** Chat messages starting with this word go to Claude. */
	public String triggerWord = "claude";
	/** Name shown above the NPC and in chat. */
	public String npcName = "Claude";
	/** Optional: a Minecraft username whose skin the NPC should wear. Empty = default skin. */
	public String skinPlayerName = "";
	/** If false, Claude cannot use the run_command tool (building still works). */
	public boolean allowCommands = true;
	/** Commands Claude is never allowed to run. */
	public List<String> blockedCommands = new ArrayList<>(List.of(
			"stop", "op", "deop", "ban", "ban-ip", "pardon", "pardon-ip", "kick", "whitelist",
			"save-off", "save-on", "save-all", "reload", "debug", "jfr", "perf", "publish", "transfer"));
	/** Ticks between build steps (20 ticks = 1 second). Lower = faster building. */
	public int ticksPerBuildStep = 3;
	/** How many tool-use rounds Claude may do per message. */
	public int maxToolRounds = 15;
	/** How many past chat turns Claude remembers. */
	public int historyTurns = 12;

	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("claude-npc.json");
	}

	public static ModConfig load() {
		Path p = path();
		ModConfig cfg = null;
		try {
			if (Files.exists(p)) {
				cfg = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), ModConfig.class);
			}
		} catch (Exception e) {
			ClaudeNpcMod.LOGGER.error("Could not read {}: {}", p, e.toString());
		}
		if (cfg == null) {
			cfg = new ModConfig();
			cfg.save();
		}
		return cfg;
	}

	public void save() {
		try {
			Files.createDirectories(path().getParent());
			Files.writeString(path(), GSON.toJson(this), StandardCharsets.UTF_8);
		} catch (IOException e) {
			ClaudeNpcMod.LOGGER.error("Could not write config: {}", e.toString());
		}
	}

	public String effectiveApiKey() {
		if (apiKey != null && !apiKey.isBlank()) return apiKey.trim();
		String env = System.getenv("ANTHROPIC_API_KEY");
		return env == null ? "" : env.trim();
	}
}
