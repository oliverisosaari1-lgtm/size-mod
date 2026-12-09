package com.claudenpc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Minimal client for the Anthropic Messages API. */
public class AnthropicClient {
	private static final URI ENDPOINT = URI.create("https://api.anthropic.com/v1/messages");
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(20))
			.build();

	public JsonObject send(String apiKey, JsonObject body) throws Exception {
		HttpRequest req = HttpRequest.newBuilder(ENDPOINT)
				.timeout(Duration.ofSeconds(240))
				.header("x-api-key", apiKey)
				.header("anthropic-version", "2023-06-01")
				.header("content-type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body.toString()))
				.build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
		if (resp.statusCode() != 200) {
			String msg = resp.body();
			try {
				msg = JsonParser.parseString(resp.body()).getAsJsonObject()
						.getAsJsonObject("error").get("message").getAsString();
			} catch (Exception ignored) {
			}
			throw new RuntimeException("API error " + resp.statusCode() + ": " + msg);
		}
		return JsonParser.parseString(resp.body()).getAsJsonObject();
	}
}
