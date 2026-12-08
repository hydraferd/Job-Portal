package com.jobportal.connector;

import com.jobportal.domain.*;
import java.util.*;

/** Strategy: one implementation per career-platform, discovered through public, read-only endpoints. */
public interface JobConnector {
    Platform platform();
    List<DiscoveredJob> fetch(Company company) throws Exception;

    default List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds) throws Exception {
        return fetch(company);
    }

    default List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds) throws Exception {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds);
    }

    default List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) throws Exception {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, staleExternalIds);
    }
}
