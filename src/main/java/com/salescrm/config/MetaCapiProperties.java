package com.salescrm.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Settings for sending lead stage changes back to Meta (Conversions API for CRM).
 * The access token is never kept in the code: set it with the META_CAPI_ACCESS_TOKEN environment variable.
 */
@Configuration
@ConfigurationProperties(prefix = "application.meta-capi", ignoreUnknownFields = true)
public class MetaCapiProperties {

    /** The dataset (CRM data source) the events are sent to. */
    private String datasetId = "1377483531227746";

    /** Access token generated for that dataset. Empty means the feature is switched off. */
    private String accessToken = "";

    private String apiVersion = "v27.0";

    private String baseUrl = "https://graph.facebook.com";

    /** The name shown in Meta for this CRM. */
    private String leadEventSource = "SSA Sales Hub CRM";

    public boolean isEnabled() {
        return accessToken != null && !accessToken.isBlank() && datasetId != null && !datasetId.isBlank();
    }

    public String getDatasetId() {
        return datasetId;
    }

    public void setDatasetId(String datasetId) {
        this.datasetId = datasetId;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    public String getApiVersion() {
        return apiVersion;
    }

    public void setApiVersion(String apiVersion) {
        this.apiVersion = apiVersion;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getLeadEventSource() {
        return leadEventSource;
    }

    public void setLeadEventSource(String leadEventSource) {
        this.leadEventSource = leadEventSource;
    }
}
