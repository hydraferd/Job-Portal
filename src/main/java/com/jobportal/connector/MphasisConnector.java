package com.jobportal.connector;

import com.jobportal.domain.Platform;
import org.springframework.stereotype.Component;

@Component
public class MphasisConnector extends AbstractRippleHireConnector {
    public MphasisConnector(Http http) {
        super(http, "mphasis.ripplehire.com", "ty4DfyWddnOrtpclQeia", "IND");
    }

    @Override
    public Platform platform() {
        return Platform.MPHASIS;
    }
}
