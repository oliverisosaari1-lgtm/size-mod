package com.claudenpc;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

public class ClaudeNpcMod implements ModInitializer {
	public static final String MOD_ID = "claudenpc";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static volatile ModConfig config;
	private static final NpcController NPC = new NpcController();
	private static final ClaudeAgent AGENT = new ClaudeAgent(NPC);

	public static ModConfig config() {
		return config;
	}

	static void setConfig(ModConfig cfg) {
		config = cfg;
	}

	@Override
	public void onInitialize() {
		config = ModConfig.load();

		ServerLifecycleEvents.SERVER_STARTED.register(NPC::setServer);
		ServerTickEvents.END_SERVER_TICK.register(server -> NPC.tick());

		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
			String text = message.signedContent();
			String request = stripTrigger(text, config.triggerWord);
			if (request == null) return;
			handleChat(sender, request);
		});

		LOGGER.info("Claude NPC loaded. Start a chat message with '{}' to talk to him.", config.triggerWord);
	}

	/** Returns the text after the trigger word, or null if the message is not for Claude. */
	static String stripTrigger(String text, String trigger) {
		String t = text.strip();
		String lower = t.toLowerCase(Locale.ROOT);
		String trig = trigger.toLowerCase(Locale.ROOT);
		if (lower.startsWith("@")) {
			lower = lower.substring(1);
			t = t.substring(1);
		}
		if (!lower.startsWith(trig)) return null;
		String rest = t.substring(trig.length());
		if (!rest.isEmpty() && Character.isLetterOrDigit(rest.charAt(0))) return null; // e.g. "claudette"
		rest = rest.replaceFirst("^[\\s,:;!.?-]+", "");
		return rest;
	}

	private static void handleChat(ServerPlayer sender, String request) {
		String lower = request.toLowerCase(Locale.ROOT).trim();
		// A few built-in commands that don't need the AI.
		switch (lower) {
			case "despawn", "go away", "bye bye" -> {
				NPC.despawn();
				return;
			}
			case "reset", "forget" -> {
				AGENT.clearHistory();
				NPC.say("Okay, I forgot our conversation.");
				return;
			}
			case "spawn", "respawn" -> {
				NPC.despawn();
				NPC.ensureSpawnedNear(sender);
				return;
			}
			default -> {
			}
		}
		boolean spawned = NPC.ensureSpawnedNear(sender);
		if (request.isBlank()) {
			if (!spawned) NPC.say("Yes? :)");
			request = "(" + sender.getName().getString() + " just called your name.)";
		}
		AGENT.handle(sender.getName().getString(), request);
	}
}
