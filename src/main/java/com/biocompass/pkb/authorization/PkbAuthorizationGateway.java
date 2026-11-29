package com.biocompass.pkb.authorization;

@FunctionalInterface
public interface PkbAuthorizationGateway {

    int MAX_BATCH_SIZE = 128;

    PkbAuthorizationDecision decide(PkbAuthorizationRequest request);

    /** Implementations without a batch transport retain individual decisions. */
    default java.util.List<PkbAuthorizationDecision> decideAll(java.util.List<PkbAuthorizationRequest> requests) {
        return requests.stream().map(this::decide).toList();
    }
}
