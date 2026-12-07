package io.utm.uss.subscriptions;

import static org.junit.jupiter.api.Assertions.*;

import io.utm.common.geo.GeoMath;
import io.utm.common.geo.Position;
import io.utm.common.model.CreateIntentResult;
import io.utm.common.model.OperationalIntent;
import io.utm.common.model.OperationalIntentState;
import io.utm.common.model.Subscription;
import io.utm.common.model.Volume4D;
import io.utm.uss.planning.IntentRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotifyingIntentRegistryTest {

    static final Position ORIGIN = new Position(51.49, -0.14);
    static final Instant T0 = Instant.parse("2026-11-30T10:00:00Z");

    static Volume4D square() {
        return new Volume4D(List.of(ORIGIN, GeoMath.fromLocalMetres(ORIGIN, 150, 0),
                GeoMath.fromLocalMetres(ORIGIN, 150, 150), GeoMath.fromLocalMetres(ORIGIN, 0, 150)),
                50, 100, T0, T0.plusSeconds(600));
    }

    /** Discovery registry that accepts everything. */
    static class Registry implements IntentRegistry {
        final Map<UUID, OperationalIntent> intents = new HashMap<>();
        boolean failNext;

        @Override
        public CreateIntentResult register(String ussId, Volume4D v) {
            var i = new OperationalIntent(UUID.randomUUID(), ussId, OperationalIntentState.ACCEPTED, v, 1);
            intents.put(i.id(), i);
            return new CreateIntentResult.Created(i);
        }

        @Override public List<OperationalIntent> findConflicts(Volume4D v) { return List.of(); }
        @Override public Optional<OperationalIntent> get(UUID id) { return Optional.ofNullable(intents.get(id)); }

        @Override
        public void cancel(UUID id) {
            updateState(id, OperationalIntentState.CANCELLED);
        }

        @Override
        public OperationalIntent updateState(UUID id, OperationalIntentState s) {
            if (failNext) {
                throw new RuntimeException("refused");
            }
            var c = intents.get(id);
            var n = new OperationalIntent(id, c.ussId(), s, c.volume(), c.version() + 1);
            intents.put(id, n);
            return n;
        }
    }

    static class Directory implements SubscriptionDirectory {
        final List<Subscription> subscribed = new ArrayList<>();
        final List<UUID> unsubscribed = new ArrayList<>();
        final List<String> notified = new ArrayList<>();
        List<Subscription> others = List.of();
        boolean down;

        @Override
        public Subscription subscribe(Subscription s) {
            if (down) {
                throw new RuntimeException("discovery down");
            }
            var created = new Subscription(UUID.randomUUID(), s.ussId(), s.footprint(), s.timeStart(), s.timeEnd(),
                    s.callbackUrl());
            subscribed.add(created);
            return created;
        }

        @Override public void unsubscribe(UUID id) { unsubscribed.add(id); }
        @Override public List<Subscription> affected(Volume4D v, String excludeUss) { return others; }

        @Override
        public void notify(String url, OperationalIntent intent) {
            if (url.contains("broken")) {
                throw new RuntimeException("peer unreachable");
            }
            notified.add(url + " " + intent.state());
        }
    }

    private Registry registry;
    private Directory directory;
    private NotifyingIntentRegistry notifying;

    @BeforeEach
    void setUp() {
        registry = new Registry();
        directory = new Directory();
        notifying = new NotifyingIntentRegistry(registry, directory, "uss-a", "http://localhost:8082", 500, Runnable::run);
    }

    private static Subscription peer(String uss, String url) {
        return new Subscription(UUID.randomUUID(), uss, square().footprint(), T0, T0.plusSeconds(600), url);
    }

    @Test
    void acceptedIntentSubscribesAroundItselfAndNotifiesNeighbours() {
        directory.others = List.of(peer("uss-b", "http://b"), peer("uss-c", "http://c"));
        var created = (CreateIntentResult.Created) notifying.register("uss-a", square());
        assertEquals(1, directory.subscribed.size());
        assertEquals("http://localhost:8082", directory.subscribed.get(0).callbackUrl());
        assertEquals(List.of("http://b ACCEPTED", "http://c ACCEPTED"), directory.notified);
        assertNotNull(created.intent());
    }

    @Test
    void stateChangesAreAnnouncedAndEndingDropsTheSubscription() {
        directory.others = List.of(peer("uss-b", "http://b"));
        var id = ((CreateIntentResult.Created) notifying.register("uss-a", square())).intent().id();
        notifying.updateState(id, OperationalIntentState.ACTIVATED);
        notifying.updateState(id, OperationalIntentState.NONCONFORMING);
        assertTrue(directory.unsubscribed.isEmpty());
        notifying.updateState(id, OperationalIntentState.ENDED);
        assertEquals(List.of("http://b ACCEPTED", "http://b ACTIVATED", "http://b NONCONFORMING", "http://b ENDED"),
                directory.notified);
        assertEquals(List.of(directory.subscribed.get(0).id()), directory.unsubscribed);
    }

    @Test
    void cancellationIsAnnouncedAndUnsubscribed() {
        directory.others = List.of(peer("uss-b", "http://b"));
        var id = ((CreateIntentResult.Created) notifying.register("uss-a", square())).intent().id();
        notifying.cancel(id);
        assertEquals("http://b CANCELLED", directory.notified.getLast());
        assertEquals(1, directory.unsubscribed.size());
    }

    @Test
    void oneSubscriberPerCallbackEvenWithSeveralSubscriptions() {
        directory.others = List.of(peer("uss-b", "http://b"), peer("uss-b", "http://b"));
        notifying.register("uss-a", square());
        assertEquals(List.of("http://b ACCEPTED"), directory.notified);
    }

    @Test
    void subscriptionAndNotificationFailuresNeverFailTheIntentOperation() {
        directory.down = true;
        directory.others = List.of(peer("uss-x", "http://broken"), peer("uss-b", "http://b"));
        var result = notifying.register("uss-a", square());
        assertInstanceOf(CreateIntentResult.Created.class, result);
        assertEquals(List.of("http://b ACCEPTED"), directory.notified, "a broken peer does not block the others");
    }

    @Test
    void aRefusedStateChangeIsNotAnnounced() {
        var id = ((CreateIntentResult.Created) notifying.register("uss-a", square())).intent().id();
        directory.others = List.of(peer("uss-b", "http://b"));
        registry.failNext = true;
        assertThrows(RuntimeException.class, () -> notifying.updateState(id, OperationalIntentState.ACTIVATED));
        assertTrue(directory.notified.isEmpty());
    }

    @Test
    void subscriptionBoxIsTheFootprintGrownByTheMargin() {
        var box = NotifyingIntentRegistry.grownBox(square().footprint(), 500);
        double[] sw = GeoMath.toLocalMetres(ORIGIN, box.get(0));
        double[] ne = GeoMath.toLocalMetres(ORIGIN, box.get(2));
        assertEquals(-500, sw[0], 0.01);
        assertEquals(-500, sw[1], 0.01);
        assertEquals(650, ne[0], 0.01);
        assertEquals(650, ne[1], 0.01);
    }

    @Test
    void neighbourCacheIgnoresStaleNotificationsAndForgetsEndedIntents() {
        var cache = new NeighbourIntents();
        UUID id = UUID.randomUUID();
        cache.accept(new OperationalIntent(id, "uss-b", OperationalIntentState.NONCONFORMING, square(), 3));
        cache.accept(new OperationalIntent(id, "uss-b", OperationalIntentState.ACTIVATED, square(), 2)); // late, older
        assertTrue(cache.isNonconforming(id.toString()));
        cache.accept(new OperationalIntent(id, "uss-b", OperationalIntentState.ENDED, square(), 4));
        assertFalse(cache.isNonconforming(id.toString()));
        assertTrue(cache.all().isEmpty());
    }
}
