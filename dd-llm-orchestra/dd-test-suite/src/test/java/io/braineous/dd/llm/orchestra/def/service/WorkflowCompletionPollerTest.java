package io.braineous.dd.llm.orchestra.def.service;

import ai.braineous.rag.prompt.observe.Console;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.braineous.dd.llm.orchestra.def.model.ExecutionResult;
import io.braineous.dd.llm.pg.model.PolicyGateResult;
import io.braineous.dd.llm.pg.model.TxStepResult;
import io.braineous.dd.llm.query.client.QueryResult;
import io.braineous.dd.llm.transaction.model.TxExecutionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

public class WorkflowCompletionPollerTest {

    private WorkflowCompletionPoller poller;

    @AfterEach
    public void stopPoller() {
        if (this.poller != null) {
            this.poller.stop();
        }
    }

    @Test
    public void test_1_multipleExecutionIdsPolledConcurrently() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 20L);

        CountDownLatch bothEntered = new CountDownLatch(2);
        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);

        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                int n = inFlight.incrementAndGet();
                maxInFlight.accumulateAndGet(n, Math::max);
                bothEntered.countDown();
                try {
                    bothEntered.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                inFlight.decrementAndGet();
                return "RUNNING";
            }
        };

        this.poller.register("exec-a", reader);
        this.poller.register("exec-b", reader);

        boolean concurrent = bothEntered.await(2, TimeUnit.SECONDS);

        Console.log("WorkflowCompletionPollerTest.test_1",
                "concurrent=" + concurrent + " maxInFlight=" + maxInFlight.get());

        assertTrue(concurrent, "both executions must enter status checks together");
        assertTrue(maxInFlight.get() >= 2, "status checks must overlap across executionIds");
        assertTrue(this.poller.isRegistered("exec-a"));
        assertTrue(this.poller.isRegistered("exec-b"));
    }

    @Test
    public void test_2_runningRemainsRegistered() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 20L);

        AtomicInteger polls = new AtomicInteger(0);
        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                polls.incrementAndGet();
                return "RUNNING";
            }
        };

        this.poller.register("exec-running", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return polls.get() >= 2;
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_2",
                "polls=" + polls.get() + " registered=" + this.poller.isRegistered("exec-running"));

        assertTrue(this.poller.isRegistered("exec-running"));
        assertFalse(this.poller.isCompleted("exec-running"));
        assertTrue(polls.get() >= 2);
    }

    @Test
    public void test_3_firstCompletedRemovesFromActivePolling() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 20L);

        AtomicInteger polls = new AtomicInteger(0);
        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                int n = polls.incrementAndGet();
                if (n == 1) {
                    return "RUNNING";
                }
                return "COMPLETED";
            }
        };

        this.poller.register("exec-done", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return poller.isCompleted("exec-done");
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_3",
                "polls=" + polls.get()
                        + " registered=" + this.poller.isRegistered("exec-done")
                        + " completed=" + this.poller.isCompleted("exec-done"));

        assertTrue(this.poller.isCompleted("exec-done"));
        assertFalse(this.poller.isRegistered("exec-done"));
    }

    @Test
    public void test_4_noStatusChecksAfterCompletion() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 20L);

        AtomicInteger polls = new AtomicInteger(0);
        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                polls.incrementAndGet();
                return "COMPLETED";
            }
        };

        this.poller.register("exec-once", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return poller.isCompleted("exec-once");
            }
        }, 2000L);

        int afterComplete = polls.get();
        Thread.sleep(120L);
        int later = polls.get();

        Console.log("WorkflowCompletionPollerTest.test_4",
                "afterComplete=" + afterComplete + " later=" + later);

        assertEquals(afterComplete, later, "no further status checks after COMPLETED");
        assertEquals(1, afterComplete);
        assertFalse(this.poller.isRegistered("exec-once"));
    }

    @Test
    public void test_5_duplicateRegistrationDoesNotCreateDuplicatePollingTasks() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 30L);

        AtomicInteger polls = new AtomicInteger(0);
        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                polls.incrementAndGet();
                return "RUNNING";
            }
        };

        this.poller.register("exec-dup", reader);
        this.poller.register("exec-dup", reader);
        this.poller.register("exec-dup", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return polls.get() >= 1;
            }
        }, 2000L);

        Thread.sleep(80L);
        int observed = polls.get();

        Console.log("WorkflowCompletionPollerTest.test_5", "observed=" + observed);

        assertTrue(this.poller.isRegistered("exec-dup"));
        assertTrue(observed >= 1);
        assertTrue(observed <= 5, "duplicate register must not multiply poll tasks, observed=" + observed);
    }

    @Test
    public void test_6_slowExecutionDoesNotSerializeIndependentExecutions() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 20L);

        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch fastCompleted = new CountDownLatch(1);
        AtomicBoolean fastCompletedDuringSlow = new AtomicBoolean(false);

        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                if ("exec-slow".equals(executionId)) {
                    slowEntered.countDown();
                    try {
                        Thread.sleep(400L);
                    } catch (InterruptedException ignored) {
                    }
                    return "RUNNING";
                }

                fastCompletedDuringSlow.set(slowEntered.getCount() == 0 && !poller.isCompleted("exec-slow"));
                fastCompleted.countDown();
                return "COMPLETED";
            }
        };

        this.poller.register("exec-slow", reader);
        assertTrue(slowEntered.await(2, TimeUnit.SECONDS), "slow execution must start polling");
        this.poller.register("exec-fast", reader);

        boolean fastDone = fastCompleted.await(2, TimeUnit.SECONDS);

        Console.log("WorkflowCompletionPollerTest.test_6",
                "fastDone=" + fastDone
                        + " fastDuringSlow=" + fastCompletedDuringSlow.get()
                        + " slowRegistered=" + this.poller.isRegistered("exec-slow"));

        assertTrue(fastDone, "fast execution must complete while slow is in-flight");
        assertTrue(this.poller.isCompleted("exec-fast"));
        assertTrue(this.poller.isRegistered("exec-slow"));
        assertTrue(fastCompletedDuringSlow.get());
    }

    @Test
    public void test_7_executeTransactionReturnsWithoutWaitingForCompletion() {

        this.poller = new WorkflowCompletionPoller(1, 20L);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Function<String, String> blockingReader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                entered.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return "RUNNING";
            }
        };

        long t0 = System.nanoTime();
        this.poller.register("exec-block", blockingReader);
        long registerMs = (System.nanoTime() - t0) / 1_000_000L;

        Console.log("WorkflowCompletionPollerTest.test_7.registerMs", Long.valueOf(registerMs));

        assertTrue(registerMs < 200L, "register must not wait for status checks, tookMs=" + registerMs);

        Executor ex = new Executor();
        ex.deactivateExeMode();
        ex.setCompletionPoller(this.poller);

        Map<String, Object> input = new HashMap<String, Object>();

        long t1 = System.nanoTime();
        ExecutionResult r = ex.executeTransaction(null, input);
        long execMs = (System.nanoTime() - t1) / 1_000_000L;

        Console.log("WorkflowCompletionPollerTest.test_7.execMs", Long.valueOf(execMs));
        Console.log("WorkflowCompletionPollerTest.test_7.result", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_NULL_WORKFLOW", r.getWhy().getReason());
        assertTrue(execMs < 200L, "executeTransaction must not wait on the poller, tookMs=" + execMs);
        assertNull(r.getExecutionId());

        release.countDown();
    }

    @Test
    public void test_8_completedExecutionIsInternallyObservable() throws Exception {

        this.poller = new WorkflowCompletionPoller(1, 20L);

        ConcurrentHashMap<String, String> observed = new ConcurrentHashMap<String, String>();

        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                observed.put(executionId, "COMPLETED");
                return "COMPLETED";
            }
        };

        this.poller.register("exec-obs", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return poller.isCompleted("exec-obs");
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_8",
                "completed=" + this.poller.isCompleted("exec-obs"));

        assertTrue(this.poller.isCompleted("exec-obs"));
        assertEquals("COMPLETED", observed.get("exec-obs"));
        assertFalse(this.poller.isRegistered("exec-obs"));
    }

    @Test
    public void test_9_sameExecutionStatusChecksDoNotOverlap() throws Exception {

        this.poller = new WorkflowCompletionPoller(2, 10L);

        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        AtomicInteger polls = new AtomicInteger(0);

        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                int n = inFlight.incrementAndGet();
                maxInFlight.accumulateAndGet(n, Math::max);
                try {
                    Thread.sleep(40L);
                } catch (InterruptedException ignored) {
                } finally {
                    inFlight.decrementAndGet();
                }
                polls.incrementAndGet();
                return "RUNNING";
            }
        };

        this.poller.register("exec-serial", reader);
        this.poller.register("exec-serial", reader);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return polls.get() >= 2;
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_9",
                "polls=" + polls.get() + " maxInFlight=" + maxInFlight.get());

        assertTrue(polls.get() >= 2);
        assertEquals(1, maxInFlight.get(), "one execution must not overlap its own status checks");
        assertTrue(this.poller.isRegistered("exec-serial"));
        assertFalse(this.poller.isCompleted("exec-serial"));
    }

    @Test
    public void test_10_fullBeamResultSurvivesRetention() {

        this.poller = new WorkflowCompletionPoller(1, 20L);
        TxExecutionResult beamResult = beamResult("tx-a", "q1", "allow_capture");

        this.poller.register("exec-a", runningReader(), beamResult);

        TxExecutionResult retained = this.poller.retainedResult("exec-a");
        Console.log("WorkflowCompletionPollerTest.test_10",
                retained == null ? "null" : retained.toJson());

        assertSame(beamResult, retained);
        assertBeamResult(retained, "tx-a", "q1", "allow_capture");
    }

    @Test
    public void test_11_eachExecutionIdMapsToItsOwnResult() {

        this.poller = new WorkflowCompletionPoller(2, 20L);
        TxExecutionResult resultA = beamResult("tx-a", "q1", "allow_capture");
        TxExecutionResult resultB = beamResult("tx-b", "q2", "deny_capture");

        this.poller.register("exec-a", runningReader(), resultA);
        this.poller.register("exec-b", runningReader(), resultB);

        Console.log("WorkflowCompletionPollerTest.test_11",
                "a=" + this.poller.retainedResult("exec-a").getDescription()
                        + " b=" + this.poller.retainedResult("exec-b").getDescription());

        assertSame(resultA, this.poller.retainedResult("exec-a"));
        assertSame(resultB, this.poller.retainedResult("exec-b"));
        assertBeamResult(this.poller.retainedResult("exec-a"), "tx-a", "q1", "allow_capture");
        assertBeamResult(this.poller.retainedResult("exec-b"), "tx-b", "q2", "deny_capture");
    }

    @Test
    public void test_12_duplicateRegistrationDoesNotReplaceOriginalResult() {

        this.poller = new WorkflowCompletionPoller(1, 20L);
        TxExecutionResult original = beamResult("tx-original", "q1", "allow_capture");
        TxExecutionResult replacement = beamResult("tx-replacement", "q9", "deny_capture");

        this.poller.register("exec-dup", runningReader(), original);
        this.poller.register("exec-dup", runningReader(), replacement);

        TxExecutionResult retained = this.poller.retainedResult("exec-dup");
        Console.log("WorkflowCompletionPollerTest.test_12",
                retained == null ? "null" : retained.getDescription());

        assertSame(original, retained);
        assertBeamResult(retained, "tx-original", "q1", "allow_capture");
    }

    @Test
    public void test_13_completionAccessesTheRetainedResult() throws Exception {

        CompletionCapture capture = new CompletionCapture();
        this.poller = capture;
        TxExecutionResult beamResult = beamResult("tx-done", "q1", "allow_capture");

        Function<String, String> reader = new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                return "COMPLETED";
            }
        };

        capture.register("exec-done", reader, beamResult);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return capture.isCompleted("exec-done");
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_13",
                "seenId=" + capture.seenId
                        + " retained=" + (capture.seen == null ? "null" : capture.seen.getDescription()));

        assertEquals("exec-done", capture.seenId);
        assertSame(beamResult, capture.seen);
        assertSame(beamResult, capture.retainedResult("exec-done"));
        assertBeamResult(capture.seen, "tx-done", "q1", "allow_capture");
        assertFalse(capture.isRegistered("exec-done"));
        assertTrue(capture.isCompleted("exec-done"));
    }

    @Test
    public void test_14_beamJsonPreservesNestedQueryExecutionJson() {

        TxExecutionResult beamResult = beamResult("tx-json", "q1", "allow_capture");
        String json = beamResult.toJson();
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonObject queryExecutionJson = root
                .getAsJsonArray("stepResults")
                .get(0).getAsJsonObject()
                .getAsJsonObject("queryResult")
                .getAsJsonObject("queryExecutionJson");
        JsonObject direct = beamResult.getStepResults().get(0).getQueryResult().toJson();

        Console.log("WorkflowCompletionPollerTest.test_14", json);

        assertTrue(queryExecutionJson.isJsonObject());
        assertEquals("allow_capture",
                queryExecutionJson.getAsJsonObject("promptValidation").get("code").getAsString());
        assertTrue(direct.get("queryExecutionJson").isJsonObject());
        assertEquals("allow_capture",
                direct.getAsJsonObject("queryExecutionJson").getAsJsonObject("promptValidation").get("code").getAsString());
    }

    @Test
    public void test_15_noPublicationBeforeCompleted() throws Exception {

        RecordingPublisher publisher = new RecordingPublisher();
        this.poller = new WorkflowCompletionPoller(1, 20L);
        this.poller.setBeamResultPublisher(publisher);
        TxExecutionResult beamResult = beamResult("tx-running", "q1", "allow_capture");
        final AtomicInteger polls = new AtomicInteger();

        this.poller.register("exec-running-pub", new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                polls.incrementAndGet();
                return "RUNNING";
            }
        }, beamResult);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return polls.get() >= 2;
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_15", "calls=" + publisher.calls.get());

        assertEquals(0, publisher.calls.get());
        assertTrue(this.poller.isRegistered("exec-running-pub"));
        assertFalse(this.poller.isCompleted("exec-running-pub"));
        assertSame(beamResult, this.poller.retainedResult("exec-running-pub"));
    }

    @Test
    public void test_16_onePublicationOfCompleteBeamJson() throws Exception {

        RecordingPublisher publisher = new RecordingPublisher();
        this.poller = new WorkflowCompletionPoller(1, 20L);
        this.poller.setBeamResultPublisher(publisher);
        TxExecutionResult beamResult = beamResult("tx-pub", "q1", "allow_capture");

        this.poller.register("exec-pub", completedReader(), beamResult);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return publisher.calls.get() == 1;
            }
        }, 2000L);

        Thread.sleep(80L);

        String published = publisher.bodies.get(0);
        JsonObject root = JsonParser.parseString(published).getAsJsonObject();
        JsonObject queryExecutionJson = root
                .getAsJsonArray("stepResults")
                .get(0).getAsJsonObject()
                .getAsJsonObject("queryResult")
                .getAsJsonObject("queryExecutionJson");

        Console.log("WorkflowCompletionPollerTest.test_16", published);

        assertEquals(1, publisher.calls.get());
        assertEquals(beamResult.toJson(), published);
        assertSame(beamResult, this.poller.retainedResult("exec-pub"));
        assertEquals("allow_capture",
                queryExecutionJson.getAsJsonObject("promptValidation").get("code").getAsString());
        assertEquals("approved", root.getAsJsonObject("gateResult").get("why").getAsString());
        assertEquals("commit-q1", root.getAsJsonObject("gateResult").get("commitId").getAsString());
        assertEquals("policy-tx-pub", root.get("policyRef").getAsString());
        assertFalse(this.poller.isRegistered("exec-pub"));
        assertTrue(this.poller.isCompleted("exec-pub"));
    }

    @Test
    public void test_17_independentExecutionsPublishIndependently() throws Exception {

        RecordingPublisher publisher = new RecordingPublisher();
        this.poller = new WorkflowCompletionPoller(2, 20L);
        this.poller.setBeamResultPublisher(publisher);
        TxExecutionResult resultA = beamResult("tx-a", "q1", "allow_capture");
        TxExecutionResult resultB = beamResult("tx-b", "q2", "deny_capture");

        this.poller.register("exec-a", completedReader(), resultA);
        this.poller.register("exec-b", completedReader(), resultB);

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return publisher.calls.get() == 2;
            }
        }, 2000L);

        Console.log("WorkflowCompletionPollerTest.test_17", "calls=" + publisher.calls.get());

        assertEquals(2, publisher.calls.get());
        assertTrue(publisher.bodies.contains(resultA.toJson()));
        assertTrue(publisher.bodies.contains(resultB.toJson()));
        assertSame(resultA, this.poller.retainedResult("exec-a"));
        assertSame(resultB, this.poller.retainedResult("exec-b"));
    }

    @Test
    public void test_18_nonCompletedStatusDoesNotPublish() throws Exception {

        RecordingPublisher publisher = new RecordingPublisher();
        this.poller = new WorkflowCompletionPoller(1, 20L);
        this.poller.setBeamResultPublisher(publisher);

        this.poller.register("exec-failed", new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                return "FAILED";
            }
        }, beamResult("tx-failed", "q1", "allow_capture"));

        Thread.sleep(120L);

        Console.log("WorkflowCompletionPollerTest.test_18", "calls=" + publisher.calls.get());

        assertEquals(0, publisher.calls.get());
        assertTrue(this.poller.isRegistered("exec-failed"));
        assertFalse(this.poller.isCompleted("exec-failed"));
    }

    @Test
    public void test_19_publicationDoesNotBlockSynchronousExecution() throws Exception {

        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        RecordingPublisher publisher = new RecordingPublisher() {
            @Override
            public void publish(String jsonBody) {
                entered.countDown();
                try {
                    if (!release.await(2L, TimeUnit.SECONDS)) {
                        fail("publication release timed out");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    fail("publication interrupted");
                }
                super.publish(jsonBody);
            }
        };

        this.poller = new WorkflowCompletionPoller(1, 20L);
        this.poller.setBeamResultPublisher(publisher);
        TxExecutionResult beamResult = beamResult("tx-async", "q1", "allow_capture");

        long start = System.nanoTime();
        this.poller.register("exec-async", completedReader(), beamResult);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        Console.log("WorkflowCompletionPollerTest.test_19", "registerMs=" + elapsedMs);

        assertTrue(elapsedMs < 500L, "synchronous registration waited " + elapsedMs + "ms");
        assertEquals(0, publisher.calls.get());
        assertTrue(entered.await(2L, TimeUnit.SECONDS));
        assertEquals(0, publisher.calls.get());

        release.countDown();

        waitUntil(new Condition() {
            @Override
            public boolean ok() {
                return publisher.calls.get() == 1;
            }
        }, 2000L);

        assertEquals(beamResult.toJson(), publisher.bodies.get(0));
        assertSame(beamResult, this.poller.retainedResult("exec-async"));
    }

    private Function<String, String> completedReader() {
        return new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                return "COMPLETED";
            }
        };
    }

    private Function<String, String> runningReader() {
        return new Function<String, String>() {
            @Override
            public String apply(String executionId) {
                return "RUNNING";
            }
        };
    }

    private TxExecutionResult beamResult(String description, String queryId, String decision) {
        JsonObject requestJson = new JsonObject();
        requestJson.addProperty("factId", "PaymentRequest:PAY-1001");

        JsonObject promptValidation = new JsonObject();
        promptValidation.addProperty("ok", Boolean.TRUE);
        promptValidation.addProperty("code", decision);

        JsonObject queryExecutionJson = new JsonObject();
        queryExecutionJson.add("promptValidation", promptValidation);
        queryExecutionJson.addProperty("rawResponse", "{\"result\":{\"decision\":\"" + decision + "\"}}");

        QueryResult queryResult = QueryResult.ok(requestJson, queryExecutionJson);

        TxStepResult step = new TxStepResult();
        step.setId(queryId);
        step.setDescription("step-" + queryId);
        step.setQueryResult(queryResult);

        List<TxStepResult> steps = new ArrayList<TxStepResult>();
        steps.add(step);

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add(queryId);

        TxExecutionResult result = new TxExecutionResult();
        result.setId(description + "-id");
        result.setDescription(description);
        result.setPolicyRef("policy-" + description);
        result.setCommitOrder(commitOrder);
        result.setStepResults(steps);
        result.setGateResult(PolicyGateResult.ok("commit-" + queryId, "approved"));
        return result;
    }

    private void assertBeamResult(TxExecutionResult result, String description, String queryId, String decision) {
        assertNotNull(result);
        assertEquals(description + "-id", result.getId());
        assertEquals(description, result.getDescription());
        assertEquals("policy-" + description, result.getPolicyRef());
        assertEquals(1, result.getCommitOrder().size());
        assertEquals(queryId, result.getCommitOrder().get(0));
        assertNotNull(result.getGateResult());
        assertTrue(result.getGateResult().isOk());
        assertEquals("approved", result.getGateResult().getWhy());
        assertEquals("commit-" + queryId, result.getGateResult().getCommitId());
        assertEquals(1, result.getStepResults().size());

        TxStepResult step = result.getStepResults().get(0);
        assertEquals(queryId, step.getId());
        assertEquals("step-" + queryId, step.getDescription());

        QueryResult queryResult = step.getQueryResult();
        assertNotNull(queryResult);
        assertTrue(queryResult.isOk());
        assertNotNull(queryResult.getRequestJson());
        assertEquals("PaymentRequest:PAY-1001", queryResult.getRequestJson().get("factId").getAsString());

        JsonObject queryExecutionJson = queryResult.getQueryExecutionJson();
        assertNotNull(queryExecutionJson);
        assertTrue(queryExecutionJson.isJsonObject());
        assertEquals(decision, queryExecutionJson.getAsJsonObject("promptValidation").get("code").getAsString());
        assertTrue(queryExecutionJson.get("rawResponse").getAsString().contains(decision));
    }

    private static class RecordingPublisher implements BeamResultPublisher {

        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> bodies = new CopyOnWriteArrayList<String>();

        @Override
        public void publish(String jsonBody) {
            this.bodies.add(jsonBody);
            this.calls.incrementAndGet();
        }
    }

    private static final class CompletionCapture extends WorkflowCompletionPoller {

        private String seenId;
        private TxExecutionResult seen;

        private CompletionCapture() {
            super(1, 20L);
        }

        @Override
        void onCompleted(String executionId) {
            this.seenId = executionId;
            this.seen = retainedResult(executionId);
            super.onCompleted(executionId);
        }
    }

    private interface Condition {
        boolean ok();
    }

    private void waitUntil(Condition condition, long timeoutMillis) throws Exception {
        long start = System.currentTimeMillis();
        while (!condition.ok()) {
            if (System.currentTimeMillis() - start > timeoutMillis) {
                fail("timed out waiting for poller condition");
            }
            Thread.sleep(10L);
        }
    }
}
