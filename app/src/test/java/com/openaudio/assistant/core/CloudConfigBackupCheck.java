package com.openaudio.assistant.core;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import org.json.JSONObject;

/** Standalone Android-runtime check: no device configuration or real credentials are used. */
public final class CloudConfigBackupCheck {
    private static Config.ServiceProfiles group(String section, String provider) {
        Map<String, String> fields = new HashMap<>(Config.INSTANCE.serviceKeys(section));
        String key = section.equals("asr") ? Config.K_ASR_OA_KEY :
            section.equals("tts") ? Config.K_TTS_VOL_KEY : Config.K_SEARCH_DEEPSEEK_KEY;
        fields.put(key, "fake-credential-1");
        Config.ServiceProfile first = new Config.ServiceProfile(section + "-1", "服务一", provider, fields);
        Map<String, String> otherFields = new HashMap<>(fields);
        otherFields.put(key, "fake-credential-2");
        Config.ServiceProfile second = new Config.ServiceProfile(section + "-2", "服务二", provider, otherFields);
        return new Config.ServiceProfiles(Arrays.asList(first, second), second.getId());
    }

    private static void rejects(JSONObject input) {
        try {
            CloudConfigBackup.INSTANCE.decode(input.toString());
            throw new AssertionError("Invalid backup was accepted");
        } catch (Exception expected) {
            // Expected: invalid input must not be imported.
        }
    }

    public static void main(String[] args) throws Exception {
        List<Config.LlmProfile> llms = Arrays.asList(
            new Config.LlmProfile("a", "模型一", "openai", "https://example.com/v1", "fake-key-1", "model-a", true, "high"),
            new Config.LlmProfile("b", "模型二", "ark", "", "fake-key-2", "model-b", false, ""));
        Config.CloudProfiles original = new Config.CloudProfiles(llms, "b", group("asr", "openai"),
            group("tts", "volcano"), group("search", "deepseek"),
            new Config.QuickSettings(false, "qweather", "fake-weather-key", "example.weather", "广州"));
        String encoded = CloudConfigBackup.INSTANCE.encode(original);
        Config.CloudProfiles decoded = CloudConfigBackup.INSTANCE.decode(encoded);
        if (!original.equals(decoded)) throw new AssertionError("Round trip lost configuration");
        JSONObject legacy = new JSONObject(encoded).put("version", 1);
        legacy.remove("quick");
        if (CloudConfigBackup.INSTANCE.decode(legacy.toString()).getQuick() != null)
            throw new AssertionError("Old backup must preserve existing quick settings");
        JSONObject badQuick = new JSONObject(encoded);
        badQuick.getJSONObject("quick").put("weatherProvider", "unknown");
        rejects(badQuick);
        JSONObject missingQuick = new JSONObject(encoded);
        missingQuick.remove("quick");
        rejects(missingQuick);
        JSONObject badVersion = new JSONObject(encoded).put("version", 99);
        rejects(badVersion);
        JSONObject badActive = new JSONObject(encoded);
        badActive.getJSONObject("asr").put("activeId", "missing");
        rejects(badActive);
        JSONObject duplicate = new JSONObject(encoded);
        duplicate.getJSONObject("llm").getJSONArray("profiles").getJSONObject(1).put("id", "a");
        rejects(duplicate);
        JSONObject badProvider = new JSONObject(encoded);
        badProvider.getJSONObject("search").getJSONArray("profiles").getJSONObject(0).put("provider", "unknown");
        rejects(badProvider);
        JSONObject unknownField = new JSONObject(encoded);
        unknownField.getJSONObject("tts").getJSONArray("profiles").getJSONObject(0).getJSONObject("fields").put("extra", "x");
        rejects(unknownField);
        System.out.println("CloudConfigBackupCheck: round trip and invalid inputs passed");
    }
}
