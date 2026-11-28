package io.braineous.dd.llm.orchestra.def.service;

import ai.braineous.rag.prompt.observe.Console;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.braineous.dd.llm.orchestra.def.model.ExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Query;
import io.braineous.dd.llm.orchestra.def.model.Transaction;
import io.braineous.dd.llm.orchestra.def.model.Workflow;
import io.braineous.dd.llm.pg.model.PolicyGateResult;
import io.braineous.dd.llm.pg.model.TxStepResult;
import io.braineous.dd.llm.query.client.QueryResult;
import io.braineous.dd.llm.transaction.model.TxExecutionRequest;
import io.braineous.dd.llm.transaction.model.TxExecutionResult;
import io.braineous.dd.llm.transaction.model.TxStepRequest;
import io.braineous.dd.llm.transaction.services.TransactionService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

public class ExecutorTest {

    private Map<String, Object> input() {
        return new HashMap<String, Object>();
    }

    @Test
    public void executeTransaction_shouldFail_whenWorkflowNull() {

        Executor ex = new Executor();
        ex.deactivateExeMode();

        ExecutionResult r = ex.executeTransaction(null, input());

        Console.log("ExecutorTest.executeTransaction_shouldFail_whenWorkflowNull", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_NULL_WORKFLOW", r.getWhy().getReason());
    }

    @Test
    public void executeTransaction_shouldFail_whenTransactionNull() {

        Workflow wf = new Workflow();
        wf.setName("wf1");
        wf.setTransaction(null);

        Executor ex = new Executor();
        ex.deactivateExeMode();

        ExecutionResult r = ex.executeTransaction(wf, input());

        Console.log("ExecutorTest.executeTransaction_shouldFail_whenTransactionNull", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_NULL_TRANSACTION", r.getWhy().getReason());
    }

    @Test
    public void executeTransaction_shouldFail_whenInputNull() {

        Workflow wf = new Workflow();
        wf.setName("wf1");
        wf.setTransaction(new Transaction());

        Executor ex = new Executor();
        ex.deactivateExeMode();

        ExecutionResult r = ex.executeTransaction(wf, null);

        Console.log("ExecutorTest.executeTransaction_shouldFail_whenInputNull", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_NULL_INPUT", r.getWhy().getReason());
    }

    @Test
    public void executeTransaction_shouldFail_whenCommitOrderEmpty() {

        Workflow wf = new Workflow();
        wf.setName("wf1");

        Transaction tx = new Transaction();
        tx.setDescription("tx1");
        tx.setCommitOrder(new ArrayList<String>());

        wf.setTransaction(tx);

        Executor ex = new Executor();
        ex.deactivateExeMode();

        ExecutionResult r = ex.executeTransaction(wf, input());

        Console.log("ExecutorTest.executeTransaction_shouldFail_whenCommitOrderEmpty", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_EMPTY_COMMIT_ORDER", r.getWhy().getReason());
    }

    @Test
    public void executeTransaction_shouldFailSurfaceGate_whenCommitOrderMismatch_uniqueQueryIds() {

        Workflow wf = new Workflow();
        wf.setName("wf1");

        Transaction tx = new Transaction();
        tx.setDescription("tx1");

        List<Query> queries = new ArrayList<Query>();
        Query q1 = new Query();
        q1.setId("q1");
        q1.setSql("select decision from llm where task = \"t1\"");
        queries.add(q1);

        tx.setQueries(queries);

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add("q1");
        commitOrder.add("q2");
        tx.setCommitOrder(commitOrder);

        wf.setTransaction(tx);

        Executor ex = new Executor();
        ex.deactivateExeMode();

        ExecutionResult r = ex.executeTransaction(wf, input());

        Console.log("ExecutorTest.executeTransaction_shouldFailSurfaceGate_whenCommitOrderMismatch_uniqueQueryIds", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_COMMIT_ORDER_MISMATCH", r.getWhy().getReason());
        assertEquals(0, r.getQueryResults().size());
    }

    // Spindle KafkaDD publication is no longer part of the v1 execution contract.
    //@Test
    public void executeTransaction_publishesApprovedBeamResultOnce() {

        TxExecutionResult beamResult = beamResult(true);
        RecordingPublisher publisher = new RecordingPublisher();
        StatusCountingExecutor ex = executor(beamResult, publisher);
        String before = beamResult.toJson();

        ExecutionResult r = ex.executeTransaction(workflow(), input());

        Console.log("ExecutorTest.executeTransaction_publishesApprovedBeamResultOnce",
                publisher.bodies.isEmpty() ? "none" : publisher.bodies.get(0));

        assertNotNull(r);
        assertTrue(r.isSuccess());
        assertNull(r.getExecutionId());
        assertEquals("wf1", r.getWorkflowName());
        assertEquals("tx1", r.getTransactionDescription());
        assertEquals(1, r.getQueryResults().size());
        assertEquals("q1", r.getQueryResults().get(0).getQueryId());
        assertTrue(r.getQueryResults().get(0).isSuccess());
        assertEquals(0, ex.statusReads);
        assertEquals(1, publisher.bodies.size());
        assertEquals(before, publisher.bodies.get(0));
        assertEquals(beamResult.toJson(), publisher.bodies.get(0));

        JsonObject root = JsonParser.parseString(publisher.bodies.get(0)).getAsJsonObject();
        JsonObject queryExecutionJson = root
                .getAsJsonArray("stepResults")
                .get(0).getAsJsonObject()
                .getAsJsonObject("queryResult")
                .getAsJsonObject("queryExecutionJson");
        assertEquals("allow_capture",
                queryExecutionJson.getAsJsonObject("promptValidation").get("code").getAsString());
        assertEquals("approved", root.getAsJsonObject("gateResult").get("why").getAsString());
        assertEquals("commit-q1", root.getAsJsonObject("gateResult").get("commitId").getAsString());
        assertEquals("policy-tx", root.get("policyRef").getAsString());
        assertFalse(root.has("executionId"));
    }

    @Test
    public void executeTransaction_doesNotPublishWhenUnapprovedOrNull() {

        RecordingPublisher unapprovedPublisher = new RecordingPublisher();
        StatusCountingExecutor unapproved = executor(beamResult(false), unapprovedPublisher);
        ExecutionResult rejected = unapproved.executeTransaction(workflow(), input());

        Console.log("ExecutorTest.executeTransaction_doesNotPublishWhenUnapprovedOrNull",
                "unapproved=" + rejected.getWhy().getReason());

        assertFalse(rejected.isSuccess());
        assertEquals("ORCH_EXEC_STOPPED", rejected.getWhy().getReason());
        assertNull(rejected.getExecutionId());
        assertEquals(0, unapproved.statusReads);
        assertEquals(0, unapprovedPublisher.bodies.size());

        RecordingPublisher nullPublisher = new RecordingPublisher();
        StatusCountingExecutor missing = executor(null, nullPublisher);
        ExecutionResult absent = missing.executeTransaction(workflow(), input());

        assertFalse(absent.isSuccess());
        assertEquals("ORCH_EXEC_STOPPED", absent.getWhy().getReason());
        assertNull(absent.getExecutionId());
        assertEquals(0, missing.statusReads);
        assertEquals(0, nullPublisher.bodies.size());
    }

    @Test
    public void executeTransaction_publishFailurePreservesSynchronousReturn() {

        TxExecutionResult beamResult = beamResult(true);
        RecordingPublisher publisher = new RecordingPublisher();
        publisher.failure = new IllegalStateException("kafkadd down");
        StatusCountingExecutor ex = executor(beamResult, publisher);

        ExecutionResult r = ex.executeTransaction(workflow(), input());

        Console.log("ExecutorTest.executeTransaction_publishFailurePreservesSynchronousReturn", r.toString());

        assertTrue(r.isSuccess());
        assertNull(r.getExecutionId());
        assertEquals("tx1", r.getTransactionDescription());
        assertEquals(0, ex.statusReads);
        assertEquals(0, publisher.bodies.size());
    }

    @Test
    public void executeCognitiveTransaction_throwsExactReasonForPreBeamFailures() {

        assertRejected(null, input(),
                "ORCH_EXEC_NULL_WORKFLOW: workflow cannot be null");

        Workflow missingTransaction = new Workflow();
        missingTransaction.setName("wf1");
        assertRejected(missingTransaction, input(),
                "ORCH_EXEC_NULL_TRANSACTION: workflow.transaction cannot be null");

        assertRejected(workflow(), null,
                "ORCH_EXEC_NULL_INPUT: execution input cannot be null");

        assertRejected(workflowWith(queries("q1"), new ArrayList<String>()), input(),
                "ORCH_EXEC_EMPTY_COMMIT_ORDER: transaction.commitOrder cannot be null/empty");

        List<String> mismatch = new ArrayList<String>();
        mismatch.add("q1");
        mismatch.add("q2");
        assertRejected(workflowWith(queries("q1"), mismatch), input(),
                "ORCH_EXEC_COMMIT_ORDER_MISMATCH: commitOrder size must equal unique query id count. commitOrderSize=2, uniqueQueryIdCount=1, queriesListSize=1");

        List<String> nullQueryId = new ArrayList<String>();
        nullQueryId.add(null);
        nullQueryId.add("q1");
        assertRejected(workflowWith(queries("q1", "q2"), nullQueryId), input(),
                "ORCH_EXEC_NULL_QUERY_ID: commitOrder contains null queryId at index 0");

        List<String> missingQuery = new ArrayList<String>();
        missingQuery.add("missing");
        assertRejected(workflowWith(queries("q1"), missingQuery), input(),
                "ORCH_EXEC_QUERY_NOT_FOUND: commitOrder references queryId not found in transaction.queries: missing");
    }

    @Test
    public void executeCognitiveTransaction_returnsOriginalBeamResultWithoutSideEffects() {

        TxExecutionResult beamResult = beamResult(true);
        CapturingTransactionService beam = new CapturingTransactionService(beamResult);
        RecordingPublisher publisher = new RecordingPublisher();
        CountingPoller poller = new CountingPoller();
        StatusCountingExecutor ex = cognitiveExecutor(beam, publisher, poller);

        TxExecutionResult returned = ex.executeCognitiveTransaction(workflow(), input());

        Console.log("ExecutorTest.executeCognitiveTransaction_returnsOriginalBeamResultWithoutSideEffects",
                returned == null ? "null" : returned.toJson());

        assertSame(beamResult, returned);
        assertTrue(returned.isApproved());
        assertEquals("beam-tx", returned.getDescription());
        assertEquals(1, beam.calls);
        assertEquals("tx1", beam.request.getDescription());
        assertEquals(1, beam.request.getCommitOrder().size());
        assertEquals("q1", beam.request.getCommitOrder().get(0));
        assertEquals(1, beam.request.getSteps().size());
        TxStepRequest step = beam.request.getSteps().get(0);
        assertEquals("q1", step.getId());
        assertEquals("step-q1", step.getDescription());
        assertEquals("select decision from llm where task = \"t1\"", step.getSql());
        assertEquals(0, publisher.bodies.size());
        assertEquals(0, poller.registrations);
        assertEquals(0, ex.statusReads);
    }

    @Test
    public void executeCognitiveTransaction_returnsUnapprovedAndNullResultsUnchanged() {

        TxExecutionResult rejected = beamResult(false);
        CapturingTransactionService unapprovedBeam = new CapturingTransactionService(rejected);
        RecordingPublisher unapprovedPublisher = new RecordingPublisher();
        CountingPoller unapprovedPoller = new CountingPoller();
        StatusCountingExecutor unapproved = cognitiveExecutor(unapprovedBeam, unapprovedPublisher, unapprovedPoller);

        TxExecutionResult returned = unapproved.executeCognitiveTransaction(workflow(), input());

        Console.log("ExecutorTest.executeCognitiveTransaction_returnsUnapprovedAndNullResultsUnchanged",
                returned.getGateResult().getWhy());

        assertSame(rejected, returned);
        assertFalse(returned.isApproved());
        assertEquals("denied", returned.getGateResult().getWhy());
        assertEquals(0, unapprovedPublisher.bodies.size());
        assertEquals(0, unapprovedPoller.registrations);
        assertEquals(0, unapproved.statusReads);

        CapturingTransactionService nullBeam = new CapturingTransactionService(null);
        RecordingPublisher nullPublisher = new RecordingPublisher();
        CountingPoller nullPoller = new CountingPoller();
        StatusCountingExecutor missing = cognitiveExecutor(nullBeam, nullPublisher, nullPoller);

        assertNull(missing.executeCognitiveTransaction(workflow(), input()));
        assertEquals(1, nullBeam.calls);
        assertEquals(0, nullPublisher.bodies.size());
        assertEquals(0, nullPoller.registrations);
        assertEquals(0, missing.statusReads);
    }

    @Test
    public void executeTransaction_nullWorkflowStillReturnsExecutionResult() {

        ExecutorSPI spi = new Executor();

        ExecutionResult r = spi.executeTransaction(null, input());

        Console.log("ExecutorTest.executeTransaction_nullWorkflowStillReturnsExecutionResult", r.toString());

        assertNotNull(r);
        assertFalse(r.isSuccess());
        assertEquals("ORCH_EXEC_NULL_WORKFLOW", r.getWhy().getReason());
        assertThrows(IllegalArgumentException.class,
                () -> spi.executeCognitiveTransaction(null, input()));
    }

    private void assertRejected(Workflow workflow, Map<String, Object> input, String message) {
        CapturingTransactionService beam = new CapturingTransactionService(beamResult(true));
        RecordingPublisher publisher = new RecordingPublisher();
        CountingPoller poller = new CountingPoller();
        StatusCountingExecutor ex = cognitiveExecutor(beam, publisher, poller);

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> ex.executeCognitiveTransaction(workflow, input));

        assertEquals(message, thrown.getMessage());
        assertEquals(0, beam.calls);
        assertEquals(0, publisher.bodies.size());
        assertEquals(0, poller.registrations);
        assertEquals(0, ex.statusReads);
    }

    private StatusCountingExecutor cognitiveExecutor(
            CapturingTransactionService beam,
            RecordingPublisher publisher,
            CountingPoller poller) {
        StatusCountingExecutor ex = new StatusCountingExecutor();
        ex.setBeamTransactionService(beam);
        ex.setBeamResultPublisher(publisher);
        ex.setCompletionPoller(poller);
        return ex;
    }

    private List<Query> queries(String... ids) {
        List<Query> queries = new ArrayList<Query>();
        for (int i = 0; i < ids.length; i++) {
            Query query = new Query();
            query.setId(ids[i]);
            query.setDescription("step-" + ids[i]);
            query.setSql("select decision from llm where task = \"" + ids[i] + "\"");
            queries.add(query);
        }
        return queries;
    }

    private Workflow workflowWith(List<Query> queries, List<String> commitOrder) {
        Workflow wf = new Workflow();
        wf.setName("wf1");
        Transaction tx = new Transaction();
        tx.setDescription("tx1");
        tx.setQueries(queries);
        tx.setCommitOrder(commitOrder);
        wf.setTransaction(tx);
        return wf;
    }

    private StatusCountingExecutor executor(TxExecutionResult scripted, RecordingPublisher publisher) {
        StatusCountingExecutor ex = new StatusCountingExecutor();
        ex.deactivateExeMode();
        ex.setBeamTransactionService(new ScriptedTransactionService(scripted));
        ex.setBeamResultPublisher(publisher);
        return ex;
    }

    private Workflow workflow() {
        Workflow wf = new Workflow();
        wf.setName("wf1");

        Query q1 = new Query();
        q1.setId("q1");
        q1.setDescription("step-q1");
        q1.setSql("select decision from llm where task = \"t1\"");

        List<Query> queries = new ArrayList<Query>();
        queries.add(q1);

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add("q1");

        Transaction tx = new Transaction();
        tx.setDescription("tx1");
        tx.setQueries(queries);
        tx.setCommitOrder(commitOrder);
        wf.setTransaction(tx);
        return wf;
    }

    private TxExecutionResult beamResult(boolean approved) {
        JsonObject requestJson = new JsonObject();
        requestJson.addProperty("factId", "PaymentRequest:PAY-1001");

        JsonObject promptValidation = new JsonObject();
        promptValidation.addProperty("ok", Boolean.TRUE);
        promptValidation.addProperty("code", "allow_capture");

        JsonObject queryExecutionJson = new JsonObject();
        queryExecutionJson.add("promptValidation", promptValidation);
        queryExecutionJson.addProperty("rawResponse", "{\"result\":{\"decision\":\"allow_capture\"}}");

        TxStepResult step = new TxStepResult();
        step.setId("q1");
        step.setDescription("step-q1");
        step.setQueryResult(QueryResult.ok(requestJson, queryExecutionJson));

        List<TxStepResult> steps = new ArrayList<TxStepResult>();
        steps.add(step);

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add("q1");

        TxExecutionResult result = new TxExecutionResult();
        result.setId("tx-id");
        result.setDescription("beam-tx");
        result.setPolicyRef("policy-tx");
        result.setCommitOrder(commitOrder);
        result.setStepResults(steps);
        if (approved) {
            result.setGateResult(PolicyGateResult.ok("commit-q1", "approved"));
        } else {
            result.setGateResult(PolicyGateResult.fail("commit-q1", "denied"));
        }
        return result;
    }

    private static final class CapturingTransactionService extends TransactionService {

        private final TxExecutionResult scripted;
        private TxExecutionRequest request;
        private int calls;

        private CapturingTransactionService(TxExecutionResult scripted) {
            this.scripted = scripted;
        }

        @Override
        public TxExecutionResult execute(TxExecutionRequest request) {
            this.calls++;
            this.request = request;
            return this.scripted;
        }
    }

    private static final class CountingPoller extends WorkflowCompletionPoller {

        private int registrations;

        @Override
        public void register(String executionId, Function<String, String> statusReader) {
            this.registrations++;
        }

        @Override
        public void register(String executionId, Function<String, String> statusReader, TxExecutionResult beamResult) {
            this.registrations++;
        }
    }

    private static final class ScriptedTransactionService extends TransactionService {

        private final TxExecutionResult scripted;

        private ScriptedTransactionService(TxExecutionResult scripted) {
            this.scripted = scripted;
        }

        @Override
        public TxExecutionResult execute(TxExecutionRequest request) {
            return this.scripted;
        }
    }

    private static final class StatusCountingExecutor extends Executor {

        private int statusReads;

        @Override
        public String getWorkflowStatus(String executionId) {
            this.statusReads++;
            return "COMPLETED";
        }
    }

    private static final class RecordingPublisher implements BeamResultPublisher {

        private final List<String> bodies = new ArrayList<String>();
        private RuntimeException failure;

        @Override
        public void publish(String jsonBody) {
            if (this.failure != null) {
                throw this.failure;
            }
            this.bodies.add(jsonBody);
        }
    }
}