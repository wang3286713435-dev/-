package com.zhuoyu.delivery.app.bimlw;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.bim-lw.automation")
public class BimLwV2AutoDiscoveryProperties {

    private boolean discoveryEnabled;
    private Long serviceUserId;
    private int pageSize = 50;

    public boolean isDiscoveryEnabled() {
        return discoveryEnabled;
    }

    public void setDiscoveryEnabled(boolean discoveryEnabled) {
        this.discoveryEnabled = discoveryEnabled;
    }

    public Long getServiceUserId() {
        return serviceUserId;
    }

    public void setServiceUserId(Long serviceUserId) {
        this.serviceUserId = serviceUserId;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public long requireServiceUserId() {
        if (!discoveryEnabled || serviceUserId == null || serviceUserId <= 0L) {
            throw new IllegalStateException(
                "BIM-LW auto discovery requires an explicit service user"
            );
        }
        if (pageSize < 1 || pageSize > 200) {
            throw new IllegalStateException(
                "BIM-LW auto discovery page size must be between 1 and 200"
            );
        }
        return serviceUserId;
    }
}
