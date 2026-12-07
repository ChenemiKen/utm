package io.utm.uss.integration;

import io.utm.common.model.ConflictResponse;
import io.utm.common.model.CreateIntentRequest;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.UpdateStateRequest;
import io.utm.common.model.Volume4D;
import io.utm.uss.planning.IllegalStateTransitionException;
import io.utm.uss.planning.IntentRegistry;
import io.utm.uss.planning.RegistryException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Talks to the discovery service's REST API. */
public class HttpIntentRegistry implements IntentRegistry {

    private final RestClient rest;

    public HttpIntentRegistry(RestClient rest) {
        this.rest = rest;
    }

    @Override
    public CreateIntentResult register(String ussId, Volume4D volume) {
        try {
            return rest.post()
                    .uri("/v1/intents")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateIntentRequest(ussId, volume))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 201) {
                            return (CreateIntentResult) new CreateIntentResult.Created(
                                    response.bodyTo(OperationalIntent.class));
                        }
                        if (status == 409) {
                            return new CreateIntentResult.Conflict(
                                    response.bodyTo(ConflictResponse.class).conflicts());
                        }
                        throw new RegistryException("Discovery service answered HTTP " + status);
                    });
        } catch (RestClientException e) {
            throw new RegistryException("Discovery service unreachable: " + e.getMessage(), e);
        }
    }

    @Override
    public List<OperationalIntent> findConflicts(Volume4D volume) {
        try {
            List<OperationalIntent> result = rest.post()
                    .uri("/v1/intents/query")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(volume)
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<OperationalIntent>>() {});
            return result == null ? List.of() : result;
        } catch (RestClientException e) {
            throw new RegistryException("Discovery service unreachable: " + e.getMessage(), e);
        }
    }

    @Override
    public void cancel(UUID intentId) {
        try {
            rest.delete().uri("/v1/intents/{id}", intentId).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new RegistryException("Could not cancel intent " + intentId + ": " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<OperationalIntent> get(UUID intentId) {
        try {
            return rest.get()
                    .uri("/v1/intents/{id}", intentId)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 200) {
                            return Optional.ofNullable(response.bodyTo(OperationalIntent.class));
                        }
                        if (status == 404) {
                            return Optional.<OperationalIntent>empty();
                        }
                        throw new RegistryException("Discovery service answered HTTP " + status);
                    });
        } catch (RestClientException e) {
            throw new RegistryException("Discovery service unreachable: " + e.getMessage(), e);
        }
    }

    @Override
    public OperationalIntent updateState(UUID intentId, OperationalIntentState state) {
        try {
            return rest.put()
                    .uri("/v1/intents/{id}/state", intentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new UpdateStateRequest(state))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 200) {
                            return response.bodyTo(OperationalIntent.class);
                        }
                        if (status == 404 || status == 409) {
                            throw new IllegalStateTransitionException("Discovery service refused " + state
                                    + " for intent " + intentId + " (HTTP " + status + ")");
                        }
                        throw new RegistryException("Discovery service answered HTTP " + status);
                    });
        } catch (RestClientException e) {
            throw new RegistryException("Discovery service unreachable: " + e.getMessage(), e);
        }
    }
}
