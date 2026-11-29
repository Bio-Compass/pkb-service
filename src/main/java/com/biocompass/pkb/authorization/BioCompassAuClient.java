package com.biocompass.pkb.authorization;

import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class BioCompassAuClient implements PkbAuthorizationGateway {

    private static final String SERVICE_HEADER = "X-BioCompass-Service";

    private final PkbAuthorizationProperties properties;
    private final RestClient restClient;

    BioCompassAuClient(PkbAuthorizationProperties properties, RestClient.Builder restClientBuilder) {
        this.properties = properties;
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.timeout());
        requestFactory.setReadTimeout(properties.timeout());
        // BAS uses Django WSGI, which needs Content-Length for the JSON body.
        this.restClient = restClientBuilder.clone()
                .requestFactory(new BufferingClientHttpRequestFactory(requestFactory)).build();
    }

    @Override
    public PkbAuthorizationDecision decide(PkbAuthorizationRequest request) {
        if (properties.decisionUrl() == null) {
            throw new PkbAuthorizationUnavailableException("BioCompass AU decision URL is not configured");
        }

        try {
            var requestSpec = restClient.post()
                    .uri(properties.decisionUrl())
                    .header(SERVICE_HEADER, properties.serviceName())
                    .contentType(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(properties.serviceToken())) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.serviceToken());
            }
            var response = requestSpec
                    .body(Map.of("input", request))
                    .retrieve()
                    .body(DecisionResponse.class);
            if (response == null || response.result() == null) {
                throw new PkbAuthorizationInvalidDecisionException("BioCompass AU returned no decision");
            }
            return response.result();
        } catch (RestClientResponseException exception) {
            if (isPermanentClientFailure(exception.getStatusCode().value())) {
                throw new PkbAuthorizationInvalidDecisionException(
                        "BioCompass AU rejected the decision request with HTTP "
                                + exception.getStatusCode().value(),
                        exception);
            }
            throw new PkbAuthorizationUnavailableException("BioCompass AU decision request failed", exception);
        } catch (RestClientException exception) {
            throw new PkbAuthorizationUnavailableException("BioCompass AU decision request failed", exception);
        }
    }

    /** One v1 decision per item, correlated by command UUID; no group allow or cached authority. */
    @Override
    public java.util.List<PkbAuthorizationDecision> decideAll(java.util.List<PkbAuthorizationRequest> requests) {
        if (requests.isEmpty()) return java.util.List.of();
        if (requests.size() > MAX_BATCH_SIZE || properties.batchDecisionUrl() == null) {
            throw new PkbAuthorizationUnavailableException("Invalid AU batch configuration");
        }
        try {
            var requestSpec = restClient.post().uri(properties.batchDecisionUrl())
                    .header(SERVICE_HEADER, properties.serviceName()).contentType(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(properties.serviceToken())) {
                requestSpec.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.serviceToken());
            }
            var response = requestSpec.body(Map.of("inputs", requests)).retrieve().body(BatchResponse.class);
            if (response == null || response.results() == null || response.results().size() != requests.size()) {
                throw new PkbAuthorizationInvalidDecisionException("BioCompass AU returned an incomplete batch");
            }
            var byId = new java.util.HashMap<java.util.UUID, PkbAuthorizationDecision>();
            for (var item : response.results()) {
                if (item == null || item.commandId() == null || item.result() == null
                        || byId.put(item.commandId(), item.result()) != null) {
                    throw new PkbAuthorizationInvalidDecisionException("BioCompass AU returned invalid correlation");
                }
            }
            return requests.stream().map(request -> {
                var decision = byId.remove(request.commandId());
                if (decision == null) throw new PkbAuthorizationInvalidDecisionException("BioCompass AU returned invalid correlation");
                return decision;
            }).toList();
        } catch (RestClientResponseException exception) {
            if (isPermanentClientFailure(exception.getStatusCode().value())) {
                throw new PkbAuthorizationInvalidDecisionException("BioCompass AU rejected the batch request", exception);
            }
            throw new PkbAuthorizationUnavailableException("BioCompass AU batch request failed", exception);
        } catch (RestClientException exception) {
            throw new PkbAuthorizationUnavailableException("BioCompass AU batch request failed", exception);
        }
    }

    private record BatchResult(@com.fasterxml.jackson.annotation.JsonProperty("command_id") java.util.UUID commandId,
                               PkbAuthorizationDecision result) {}
    private record BatchResponse(java.util.List<BatchResult> results) {}

    private static boolean isPermanentClientFailure(int statusCode) {
        return statusCode >= 400
                && statusCode < 500
                && statusCode != 408
                && statusCode != 425
                && statusCode != 429;
    }

    private record DecisionResponse(PkbAuthorizationDecision result) {}
}
