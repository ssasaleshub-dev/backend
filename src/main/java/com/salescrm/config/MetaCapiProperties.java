package com.salescrm.config;

import java.util.ArrayList;
import java.util.List;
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

    /** More Meta accounts. Leads from their pages go to their own dataset; every other lead goes to the main one. */
    private List<Account> accounts = new ArrayList<>();

    /** Where events are sent: one dataset and the token made for it. */
    public record Target(String name, String datasetId, String accessToken) {}

    /** True when at least one account can send. */
    public boolean isEnabled() {
        return !targets().isEmpty();
    }

    /** Every account that is fully set up, the main one first. */
    public List<Target> targets() {
        List<Target> out = new ArrayList<>();
        Target main = mainTarget();
        if (main != null) {
            out.add(main);
        }
        for (Account account : accounts) {
            if (account.isReady()) {
                out.add(account.toTarget());
            }
        }
        return out;
    }

    /** The account for a lead from this Facebook page, or null when nothing is set up for it. */
    public Target targetForPage(String pageId) {
        if (pageId != null && !pageId.isBlank()) {
            for (Account account : accounts) {
                if (account.isReady() && account.hasPage(pageId.trim())) {
                    return account.toTarget();
                }
            }
        }
        return mainTarget();
    }

    /** The account an event was first sent to. Events saved before accounts existed have no dataset: they use the main one. */
    public Target targetForDataset(String dataset) {
        if (dataset == null || dataset.isBlank()) {
            return mainTarget();
        }
        return targets().stream().filter(t -> t.datasetId().equals(dataset)).findFirst().orElse(null);
    }

    private Target mainTarget() {
        return isSet(accessToken) && isSet(datasetId) ? new Target("Main", datasetId.trim(), accessToken.trim()) : null;
    }

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    public List<Account> getAccounts() {
        return accounts;
    }

    public void setAccounts(List<Account> accounts) {
        this.accounts = accounts != null ? accounts : new ArrayList<>();
    }

    public static class Account {

        private String name;

        /** Facebook page ids of this account, separated by commas. */
        private String pageIds;

        private String datasetId;
        private String accessToken;

        boolean isReady() {
            return isSet(pageIds) && isSet(datasetId) && isSet(accessToken);
        }

        boolean hasPage(String pageId) {
            for (String id : pageIds.split(",")) {
                if (pageId.equals(id.trim())) {
                    return true;
                }
            }
            return false;
        }

        Target toTarget() {
            return new Target(isSet(name) ? name.trim() : "Account", datasetId.trim(), accessToken.trim());
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getPageIds() {
            return pageIds;
        }

        public void setPageIds(String pageIds) {
            this.pageIds = pageIds;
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
