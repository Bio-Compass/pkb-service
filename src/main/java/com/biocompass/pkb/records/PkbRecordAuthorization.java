package com.biocompass.pkb.records;

import com.biocompass.pkb.authorization.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service @RequiredArgsConstructor
public class PkbRecordAuthorization {
    private final PkbAuthorizationGateway gateway;
    public String authorize(PkbRecordAuthority authority, String action, String entityType, String subtype,
            String sourceType, List<String> privacy, List<String> consent, UUID itemId) {
        return validate(authority, action, gateway.decide(request(authority, action, entityType, subtype,
                sourceType, privacy, consent, itemId)));
    }

    public void authorizeAggregationItems(PkbRecordAuthority authority, String entity, String subtype,
            List<com.biocompass.pkb.records.persistence.PkbSourceRecordAccess> items) {
        for (int offset = 0; offset < items.size(); offset += PkbAuthorizationGateway.MAX_BATCH_SIZE) {
            var requests = items.subList(offset, Math.min(items.size(), offset + PkbAuthorizationGateway.MAX_BATCH_SIZE))
                    .stream().map(item -> request(authority, "aggregate", entity, subtype, item.sourceType(),
                            item.privacyScope(), item.consentScope(), item.itemId())).toList();
            var decisions = gateway.decideAll(requests);
            if (decisions == null || decisions.size() != requests.size()) throw new PkbRecordFailure(503, "unavailable");
            decisions.forEach(decision -> validate(authority, "aggregate", decision));
        }
    }

    private PkbAuthorizationRequest request(PkbRecordAuthority authority, String action, String entityType,
            String subtype, String sourceType, List<String> privacy, List<String> consent, UUID itemId) {
        var actor = new PkbAuthorizationRequest.Actor(authority.actorId(), authority.userId(), false, Set.of(),
                authority.permissions(), authority.purposeOfUse());
        var resource = new PkbAuthorizationRequest.Resource(authority.userId(), "source_record", sourceType,
                consent, privacy, itemId == null ? Map.of() : Map.of("item_id", itemId),
                Map.of("source_system", authority.producer(), "entity_type", entityType, "subtype", subtype));
        return new PkbAuthorizationRequest(UUID.randomUUID(), action, authority.producer(), actor, resource, null);
    }

    private String validate(PkbRecordAuthority authority, String action, PkbAuthorizationDecision decision) {
        if (decision == null) throw new PkbRecordFailure(503, "unavailable");
        if (!decision.allowed()) throw new PkbRecordFailure(403, "forbidden");
        if (!action.equals(decision.action()) || !authority.userId().equals(decision.targetUserId())
                || decision.decisionReference() == null || decision.decisionReference().isBlank()
                || !decision.obligations().isEmpty()) throw new PkbRecordFailure(503, "unavailable");
        return decision.decisionReference();
    }
}
