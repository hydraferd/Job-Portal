package com.jobportal.connector;

import com.jobportal.domain.Platform;
import org.springframework.stereotype.Component;

@Component
public class LTIMindtreeConnector extends AbstractRippleHireConnector {
    public LTIMindtreeConnector(Http http) {
        super(http, "ltimindtree.ripplehire.com", "xviyQvbnyYZdGtozXoNm", "India");
    }

    @Override
    public Platform platform() {
        return Platform.LTIMINDTREE;
    }
}
