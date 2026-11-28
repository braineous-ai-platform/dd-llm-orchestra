package io.braineous.dd.llm.orchestra.def.service;

import ai.braineous.rag.prompt.cgo.api.Fact;
import ai.braineous.rag.prompt.models.cgo.graph.GraphBuilder;
import ai.braineous.rag.prompt.observe.Console;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.braineous.dd.llm.orchestra.def.model.ExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Query;
import io.braineous.dd.llm.orchestra.def.model.QueryExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Transaction;
import io.braineous.dd.llm.orchestra.def.model.Workflow;
import io.braineous.dd.llm.orchestra.wf.runtime.ConductorClientService;
import io.braineous.dd.llm.pg.model.TxStepResult;
import io.braineous.dd.llm.query.client.QueryResult;
import io.braineous.dd.llm.transaction.model.TxExecutionResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

@QuarkusTest
public class ExecutorSPIIT {

    private static final String PAY_1001 = "PaymentRequest:PAY-1001";
    private static final String CUST_2001 = "CustomerAccount:CUST-2001";
    private static final String PM_3001 = "PaymentMethod:PM-3001";
    private static final String RISK_4001 = "RiskProfile:RISK-4001";
    private static final String POL_5001 = "MerchantPolicy:POL-5001";

    private static final String PAY_1001_TEXT =
            "{\"id\":\"PaymentRequest:PAY-1001\",\"kind\":\"PaymentRequest\",\"mode\":\"atomic\",\"amount\":\"125.00\",\"currency\":\"USD\"}";
    private static final String CUST_2001_TEXT =
            "{\"id\":\"CustomerAccount:CUST-2001\",\"kind\":\"CustomerAccount\",\"mode\":\"atomic\",\"status\":\"ACTIVE\"}";
    private static final String PM_3001_TEXT =
            "{\"id\":\"PaymentMethod:PM-3001\",\"kind\":\"PaymentMethod\",\"mode\":\"atomic\",\"type\":\"CARD\"}";
    private static final String RISK_4001_TEXT =
            "{\"id\":\"RiskProfile:RISK-4001\",\"kind\":\"RiskProfile\",\"mode\":\"atomic\",\"level\":\"LOW\"}";
    private static final String POL_5001_TEXT =
            "{\"id\":\"MerchantPolicy:POL-5001\",\"kind\":\"MerchantPolicy\",\"mode\":\"atomic\",\"capture\":\"AUTO\"}";

    @Inject
    private ExecutorSPI executor;

    @Inject
    private WorkflowCompletionPoller poller;

    @Inject
    private ConductorClientService clientService;

    @Test
    public void test_1() {

        GraphBuilder graphBuilder = GraphBuilder.getInstance();
        graphBuilder.clear();

        graphBuilder.addNode(payFact(PAY_1001, PAY_1001_TEXT));
        graphBuilder.addNode(payFact(CUST_2001, CUST_2001_TEXT));
        graphBuilder.addNode(payFact(PM_3001, PM_3001_TEXT));
        graphBuilder.addNode(payFact(RISK_4001, RISK_4001_TEXT));
        graphBuilder.addNode(payFact(POL_5001, POL_5001_TEXT));

        Workflow workflow = buildWorkflow();

        Map<String, Object> input = new HashMap<String, Object>();
        input.put("k1", "v1");

        ExecutionResult result = executor.executeTransaction(workflow, input);

        Console.log("ExecutorSPIIT.test_1", "executionResult=" + result);

        Assertions.assertNotNull(result);
        Assertions.assertTrue(result.isSuccess());

        String assignedName = result.getWorkflowName();
        Assertions.assertNotNull(assignedName, "Spindle-assigned workflow name must be present");
        Assertions.assertFalse(assignedName.trim().isEmpty(), "Spindle-assigned workflow name must be non-blank");
        Assertions.assertEquals(assignedName, workflow.getName());
        Console.log("it.workflow.name", assignedName);

        String executionId = result.getExecutionId();
        Assertions.assertNotNull(executionId, "Conductor executionId must be present");
        Assertions.assertFalse(executionId.trim().isEmpty(), "Conductor executionId must be non-blank");

        boolean registeredAtStart = this.poller.isRegistered(executionId);
        boolean completedAtStart = this.poller.isCompleted(executionId);
        Console.log("it.poller.registered",
                "executionId=" + executionId
                        + " registered=" + registeredAtStart
                        + " completed=" + completedAtStart);
        Assertions.assertTrue(registeredAtStart, "execution must be registered with the completion poller");
        Assertions.assertFalse(completedAtStart, "execution must still be polling before Conductor completion");

        List<QueryExecutionResult> queryResults = result.getQueryResults();
        Assertions.assertNotNull(queryResults);
        Assertions.assertEquals(3, queryResults.size());

        QueryExecutionResult r1 = queryResults.get(0);
        QueryExecutionResult r2 = queryResults.get(1);
        QueryExecutionResult r3 = queryResults.get(2);

        Assertions.assertNotNull(r1);
        Assertions.assertNotNull(r2);
        Assertions.assertNotNull(r3);

        Assertions.assertEquals("q1_fetch_options", r1.getQueryId());
        Assertions.assertEquals("q2_rank_and_pick", r2.getQueryId());
        Assertions.assertEquals("q3_customer_message", r3.getQueryId());

        Assertions.assertTrue(r1.isSuccess());
        Assertions.assertTrue(r2.isSuccess());
        Assertions.assertTrue(r3.isSuccess());

        Assertions.assertEquals("EXECUTED", r1.getStatus());
        Assertions.assertEquals("EXECUTED", r2.getStatus());
        Assertions.assertEquals("EXECUTED", r3.getStatus());

        String p1 = r1.getQueryResultJson();
        String p2 = r2.getQueryResultJson();
        String p3 = r3.getQueryResultJson();

        Assertions.assertNotNull(p1, "q1 queryResultJson must be present");
        Assertions.assertNotNull(p2, "q2 queryResultJson must be present");
        Assertions.assertNotNull(p3, "q3 queryResultJson must be present");
        Assertions.assertFalse(p1.trim().isEmpty(), "q1 queryResultJson must be non-blank");
        Assertions.assertFalse(p2.trim().isEmpty(), "q2 queryResultJson must be non-blank");
        Assertions.assertFalse(p3.trim().isEmpty(), "q3 queryResultJson must be non-blank");

        Assertions.assertTrue(p1.contains("queryExecutionJson"), "q1 must contain Beam QueryResult.queryExecutionJson");
        Assertions.assertTrue(p2.contains("queryExecutionJson"), "q2 must contain Beam QueryResult.queryExecutionJson");
        Assertions.assertTrue(p3.contains("queryExecutionJson"), "q3 must contain Beam QueryResult.queryExecutionJson");
        Assertions.assertTrue(p1.contains("requestJson"), "q1 must contain Beam QueryResult.requestJson");
        Assertions.assertTrue(p2.contains("requestJson"), "q2 must contain Beam QueryResult.requestJson");
        Assertions.assertTrue(p3.contains("requestJson"), "q3 must contain Beam QueryResult.requestJson");

        Console.log("it.query.surface",
                "q1 id=" + r1.getQueryId() + " success=" + r1.isSuccess()
                        + " status=" + r1.getStatus() + " why=" + r1.getWhy());
        Console.log("it.query.surface",
                "q2 id=" + r2.getQueryId() + " success=" + r2.isSuccess()
                        + " status=" + r2.getStatus() + " why=" + r2.getWhy());
        Console.log("it.query.surface",
                "q3 id=" + r3.getQueryId() + " success=" + r3.isSuccess()
                        + " status=" + r3.getStatus() + " why=" + r3.getWhy());
        Console.log("it.query.payload", "q1 queryResultJson=" + p1);
        Console.log("it.query.payload", "q2 queryResultJson=" + p2);
        Console.log("it.query.payload", "q3 queryResultJson=" + p3);

        waitForWorkflowCompletion(executionId, 60_000L);

        String spiStatus = executor.getWorkflowStatus(executionId);
        Console.log("it.spi.workflow.status", "executionId=" + executionId + " status=" + spiStatus);
        Assertions.assertEquals("COMPLETED", spiStatus);

        waitForPollerCompletion(executionId, 10_000L);
        assertRemainsUnregistered(executionId, 1_000L);
    }

    @Test
    public void cognitiveTransactionReturnsAuthoritativeBeamResult() throws Exception {

        GraphBuilder graphBuilder = GraphBuilder.getInstance();
        graphBuilder.clear();
        graphBuilder.addNode(payFact(PAY_1001, PAY_1001_TEXT));
        graphBuilder.addNode(payFact(CUST_2001, CUST_2001_TEXT));
        graphBuilder.addNode(payFact(PM_3001, PM_3001_TEXT));
        graphBuilder.addNode(payFact(RISK_4001, RISK_4001_TEXT));
        graphBuilder.addNode(payFact(POL_5001, POL_5001_TEXT));

        Workflow workflow = buildWorkflow();
        String workflowName = "cognitive_spi_it_" + System.currentTimeMillis();
        workflow.setName(workflowName);

        Map<String, Object> input = new HashMap<String, Object>();
        input.put("k1", "v1");

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(new Tee(original, captured), true, StandardCharsets.UTF_8));
        TxExecutionResult result;
        try {
            result = executor.executeCognitiveTransaction(workflow, input);
        } finally {
            System.setOut(original);
        }

        String log = captured.toString(StandardCharsets.UTF_8);
        Console.log("ExecutorSPIIT.cognitive", result == null ? "null" : result.toJson());

        Assertions.assertNotNull(result);
        Assertions.assertEquals(workflow.getTransaction().getDescription(), result.getDescription());
        Assertions.assertTrue(result.isApproved());
        Assertions.assertNotNull(result.getGateResult());
        Assertions.assertTrue(result.getGateResult().isOk());
        Assertions.assertNotNull(result.getGateResult().getWhy());
        Assertions.assertFalse(result.getGateResult().getWhy().trim().isEmpty());

        Assertions.assertEquals(3, result.getCommitOrder().size());
        Assertions.assertEquals("q1_fetch_options", result.getCommitOrder().get(0));
        Assertions.assertEquals("q2_rank_and_pick", result.getCommitOrder().get(1));
        Assertions.assertEquals("q3_customer_message", result.getCommitOrder().get(2));

        Assertions.assertEquals(3, result.getStepResults().size());
        String[] descriptions = new String[] {
                "Gather viable rebooking options.",
                "Rank options and pick best.",
                "Draft customer message."
        };
        for (int i = 0; i < result.getStepResults().size(); i++) {
            TxStepResult step = result.getStepResults().get(i);
            Assertions.assertEquals(result.getCommitOrder().get(i), step.getId());
            Assertions.assertEquals(descriptions[i], step.getDescription());
            QueryResult queryResult = step.getQueryResult();
            Assertions.assertNotNull(queryResult);
            Assertions.assertTrue(queryResult.isOk());
            Assertions.assertNotNull(queryResult.getRequestJson());
            Assertions.assertTrue(queryResult.getRequestJson().isJsonObject());
            JsonObject queryExecutionJson = queryResult.getQueryExecutionJson();
            Assertions.assertNotNull(queryExecutionJson);
            Assertions.assertTrue(queryExecutionJson.isJsonObject());
            Assertions.assertFalse(queryExecutionJson.entrySet().isEmpty());
        }

        JsonObject published = JsonParser.parseString(result.toJson()).getAsJsonObject();
        Assertions.assertFalse(published.has("executionId"));

        Assertions.assertFalse(log.contains("workflow.completion.kafkadd.status"), log);
        Assertions.assertFalse(log.contains("executor.kafkadd.publish.error"), log);
        Assertions.assertFalse(log.contains("__success_executionid___"), log);
        Assertions.assertFalse(this.poller.isRegistered(workflowName));
        Assertions.assertFalse(this.poller.isCompleted(workflowName));
        assertNoConductorWorkflow(workflowName);
    }

    private void assertNoConductorWorkflow(String workflowName) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> metadata = client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:8080/api/metadata/workflow/" + workflowName))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        Assertions.assertEquals(404, metadata.statusCode(), metadata.body());

        String query = URLEncoder.encode("workflowType=\"" + workflowName + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> search = client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:8080/api/workflow/search?start=0&size=10&query=" + query))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        Assertions.assertEquals(200, search.statusCode(), search.body());
        JsonObject body = JsonParser.parseString(search.body()).getAsJsonObject();
        Assertions.assertEquals(0, body.get("totalHits").getAsInt(), search.body());

        HttpResponse<String> running = client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:8080/api/workflow/running/" + workflowName))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        Assertions.assertEquals(200, running.statusCode(), running.body());
        Assertions.assertEquals("[]", running.body().trim(), running.body());
    }

    private static final class Tee extends OutputStream {
        private final OutputStream first;
        private final OutputStream second;

        private Tee(OutputStream first, OutputStream second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public void write(int value) throws IOException {
            this.first.write(value);
            this.second.write(value);
        }
    }

    private Workflow buildWorkflow() {

        Workflow workflow = new Workflow();
        workflow.setDescription("Rebook disrupted passengers");

        Transaction tx = new Transaction();
        tx.setDescription("Agentic flow: gather → decide → draft. Commit after HITL approval.");

        List<Query> queries = new ArrayList<Query>();

        String PAY_1001 = "PaymentRequest:PAY-1001";
        String CUST_2001 = "CustomerAccount:CUST-2001";
        String PM_3001 = "PaymentMethod:PM-3001";
        String RISK_4001 = "RiskProfile:RISK-4001";
        String POL_5001 = "MerchantPolicy:POL-5001";

        String sql = ""
                + "select from llm "
                + "where factId = '" + PAY_1001 + "' "
                + "and relatedFactIds = '"
                + CUST_2001 + ","
                + PM_3001 + ","
                + RISK_4001 + ","
                + POL_5001 + "' "
                + "expression = '' "
                + "definition = 'When the expression is true, respond with exactly success. Otherwise, respond with exactly fail. The only legal replies are the single word success or the single word fail. Use lowercase only. Return no punctuation or additional text.'";

        Query q1 = new Query();
        q1.setId("q1_fetch_options");
        q1.setDescription("Gather viable rebooking options.");
        q1.setSql(sql);
        queries.add(q1);

        Query q2 = new Query();
        q2.setId("q2_rank_and_pick");
        q2.setDescription("Rank options and pick best.");
        q2.setSql(sql);
        queries.add(q2);

        Query q3 = new Query();
        q3.setId("q3_customer_message");
        q3.setDescription("Draft customer message.");
        q3.setSql(sql);
        queries.add(q3);

        tx.setQueries(queries);

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add("q1_fetch_options");
        commitOrder.add("q2_rank_and_pick");
        commitOrder.add("q3_customer_message");

        tx.setCommitOrder(commitOrder);

        workflow.setTransaction(tx);

        return workflow;
    }

    private Fact payFact(String id, String text) {
        return new Fact(id, text, new HashSet<String>(), "atomic");
    }

    private void waitForWorkflowCompletion(String workflowId, long timeoutMillis) {
        long start = System.currentTimeMillis();

        while (true) {

            com.netflix.conductor.common.run.Workflow wf =
                    workflowClient().getWorkflow(workflowId, true);

            if (wf == null) {
                Assertions.fail("Workflow not found: " + workflowId);
            }

            String status = String.valueOf(wf.getStatus());
            Console.log("it.workflow.status", "id=" + workflowId + " status=" + status);

            if ("COMPLETED".equals(status)) {
                return;
            }

            if ("FAILED".equals(status) || "TERMINATED".equals(status) || "TIMED_OUT".equals(status)) {
                Console.log("it.workflow.dump", String.valueOf(wf));
                Assertions.fail("Workflow ended non-successfully: " + status + " id=" + workflowId);
            }

            long elapsed = System.currentTimeMillis() - start;
            if (elapsed > timeoutMillis) {
                Console.log("it.workflow.dump", String.valueOf(wf));
                Assertions.fail("Timeout waiting for COMPLETED. id=" + workflowId + " lastStatus=" + status);
            }

            sleep(250);
        }
    }

    private com.netflix.conductor.client.http.WorkflowClient workflowClient() {
        return clientService.getWorkflowClient();
    }

    private void waitForPollerCompletion(String executionId, long timeoutMillis) {
        long start = System.currentTimeMillis();

        while (true) {
            boolean completed = this.poller.isCompleted(executionId);
            boolean registered = this.poller.isRegistered(executionId);
            Console.log("it.poller.state",
                    "executionId=" + executionId
                            + " completed=" + completed
                            + " registered=" + registered);

            if (completed && !registered) {
                return;
            }

            long elapsed = System.currentTimeMillis() - start;
            if (elapsed > timeoutMillis) {
                Assertions.fail("Timeout waiting for poller to observe COMPLETED. executionId="
                        + executionId
                        + " completed=" + completed
                        + " registered=" + registered);
            }

            sleep(50);
        }
    }

    private void assertRemainsUnregistered(String executionId, long windowMillis) {
        long start = System.currentTimeMillis();

        while (true) {
            boolean completed = this.poller.isCompleted(executionId);
            boolean registered = this.poller.isRegistered(executionId);

            if (!completed || registered) {
                Assertions.fail("completed execution must stay unregistered. executionId="
                        + executionId
                        + " completed=" + completed
                        + " registered=" + registered);
            }

            long elapsed = System.currentTimeMillis() - start;
            if (elapsed >= windowMillis) {
                Console.log("it.poller.stable",
                        "executionId=" + executionId
                                + " completed=" + completed
                                + " registered=" + registered
                                + " windowMs=" + windowMillis);
                return;
            }

            sleep(50);
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
        }
    }
}
