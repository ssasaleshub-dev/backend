package com.salescrm.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Settings for the staff help assistant (Google Gemini).
 * The API key is never kept in the code: set it with the GEMINI_API_KEY environment variable.
 */
@Configuration
@ConfigurationProperties(prefix = "application.gemini", ignoreUnknownFields = true)
public class GeminiProperties {

    /** Empty means the assistant is switched off. */
    private String apiKey = "";

    /** Model id from Google AI Studio (for example gemini-2.5-flash). */
    private String model = "gemini-2.5-flash";

    private String baseUrl = "https://generativelanguage.googleapis.com";

    /** How many questions one staff member can ask per day (keeps the free tier from running out). */
    private int dailyLimitPerUser = 40;

    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank() && model != null && !model.isBlank();
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public int getDailyLimitPerUser() {
        return dailyLimitPerUser;
    }

    public void setDailyLimitPerUser(int dailyLimitPerUser) {
        this.dailyLimitPerUser = dailyLimitPerUser;
    }
}
