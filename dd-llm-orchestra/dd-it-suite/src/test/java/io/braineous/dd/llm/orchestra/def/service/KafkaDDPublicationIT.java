package io.braineous.dd.llm.orchestra.def.service;

import ai.braineous.rag.prompt.cgo.api.Fact;
import ai.braineous.rag.prompt.models.cgo.graph.GraphBuilder;
import ai.braineous.rag.prompt.observe.Console;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.braineous.dd.llm.orchestra.def.model.ExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Query;
import io.braineous.dd.llm.orchestra.def.model.QueryExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Transaction;
import io.braineous.dd.llm.orchestra.def.model.Workflow;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

// Spindle KafkaDD publication is no longer part of the v1 execution contract.
//@QuarkusTest
public class KafkaDDPublicationIT {

    private static final String TOPIC = "ingestion";
    private static final String BROKER_CONTAINER = "motion-kafka-1";
    private static final String BOOTSTRAP = "kafka:9092";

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

    //@Test
    public void approvedBeamResultIsPublishedToIngestion() throws Exception {

        String marker = "kafkadd-it-" + UUID.randomUUID();
        ensureIngestionTopic();

        GraphBuilder graphBuilder = GraphBuilder.getInstance();
        graphBuilder.clear();
        graphBuilder.addNode(payFact(PAY_1001, PAY_1001_TEXT));
        graphBuilder.addNode(payFact(CUST_2001, CUST_2001_TEXT));
        graphBuilder.addNode(payFact(PM_3001, PM_3001_TEXT));
        graphBuilder.addNode(payFact(RISK_4001, RISK_4001_TEXT));
        graphBuilder.addNode(payFact(POL_5001, POL_5001_TEXT));

        Workflow workflow = buildWorkflow(marker);
        Map<String, Object> input = new HashMap<String, Object>();
        input.put("k1", "v1");

        ExecutionResult result = executor.executeTransaction(workflow, input);

        Console.log("KafkaDDPublicationIT.executionResult", String.valueOf(result));

        Assertions.assertNotNull(result);
        Assertions.assertTrue(result.isSuccess());
        Assertions.assertEquals(marker, result.getTransactionDescription());
        Assertions.assertNotNull(result.getExecutionId());
        Assertions.assertFalse(result.getExecutionId().trim().isEmpty());
        Assertions.assertFalse(this.poller.isCompleted(result.getExecutionId()),
                "publication must be observable before Conductor completion");
        assertSynchronousQueryResults(result);

        List<String> records = waitForMarker(marker, 20_000L);
        Assertions.assertEquals(1, records.size(), "observed ingestion records for " + marker);

        String record = records.get(0);
        Console.log("KafkaDDPublicationIT.kafka.record", record);

        JsonObject root = JsonParser.parseString(record).getAsJsonObject();
        Assertions.assertEquals(marker, root.get("description").getAsString());
        Assertions.assertFalse(root.has("executionId"));
        Assertions.assertEquals("q1_fetch_options", root.getAsJsonArray("commitOrder").get(0).getAsString());
        Assertions.assertEquals("q2_rank_and_pick", root.getAsJsonArray("commitOrder").get(1).getAsString());
        Assertions.assertEquals("q3_customer_message", root.getAsJsonArray("commitOrder").get(2).getAsString());

        JsonObject gateResult = root.getAsJsonObject("gateResult");
        Assertions.assertNotNull(gateResult);
        Assertions.assertTrue(gateResult.get("ok").getAsBoolean());

        Assertions.assertEquals(3, root.getAsJsonArray("stepResults").size());
        for (int i = 0; i < result.getQueryResults().size(); i++) {
            QueryExecutionResult returned = result.getQueryResults().get(i);
            JsonObject step = stepById(root, returned.getQueryId());
            JsonObject publishedQuery = step.getAsJsonObject("queryResult");
            JsonObject returnedQuery = JsonParser.parseString(returned.getQueryResultJson()).getAsJsonObject();

            Assertions.assertTrue(publishedQuery.get("queryExecutionJson").isJsonObject());
            Assertions.assertEquals(returnedQuery.get("id"), publishedQuery.get("id"));
            Assertions.assertEquals(returnedQuery.get("ok"), publishedQuery.get("ok"));
            Assertions.assertEquals(returnedQuery.get("requestJson"), publishedQuery.get("requestJson"));
            Assertions.assertEquals(returnedQuery.get("queryExecutionJson"), publishedQuery.get("queryExecutionJson"));
        }

        Thread.sleep(1500L);
        Assertions.assertEquals(1, recordsContaining(marker).size());
    }

    private void assertSynchronousQueryResults(ExecutionResult result) {
        List<QueryExecutionResult> queryResults = result.getQueryResults();
        Assertions.assertNotNull(queryResults);
        Assertions.assertEquals(3, queryResults.size());

        Assertions.assertEquals("q1_fetch_options", queryResults.get(0).getQueryId());
        Assertions.assertEquals("q2_rank_and_pick", queryResults.get(1).getQueryId());
        Assertions.assertEquals("q3_customer_message", queryResults.get(2).getQueryId());

        for (int i = 0; i < queryResults.size(); i++) {
            QueryExecutionResult queryResult = queryResults.get(i);
            Assertions.assertTrue(queryResult.isSuccess());
            Assertions.assertEquals("EXECUTED", queryResult.getStatus());
            String payload = queryResult.getQueryResultJson();
            Assertions.assertNotNull(payload);
            Assertions.assertFalse(payload.trim().isEmpty());
            JsonObject parsed = JsonParser.parseString(payload).getAsJsonObject();
            Assertions.assertTrue(parsed.get("queryExecutionJson").isJsonObject());
            Assertions.assertTrue(parsed.get("requestJson").isJsonObject());
        }
    }

    private JsonObject stepById(JsonObject root, String queryId) {
        for (JsonElement element : root.getAsJsonArray("stepResults")) {
            JsonObject step = element.getAsJsonObject();
            if (queryId.equals(step.get("id").getAsString())) {
                return step;
            }
        }
        Assertions.fail("published step not found: " + queryId);
        return null;
    }

    private void ensureIngestionTopic() throws Exception {
        CommandResult created = run(20L,
                "docker", "exec", BROKER_CONTAINER,
                "kafka-topics",
                "--bootstrap-server", BOOTSTRAP,
                "--create",
                "--if-not-exists",
                "--topic", TOPIC,
                "--partitions", "1",
                "--replication-factor", "1");
        Console.log("KafkaDDPublicationIT.topic", created.stdout + created.stderr);
        Assertions.assertEquals(0, created.exitCode, created.stderr);
    }

    private List<String> waitForMarker(String marker, long timeoutMillis) throws Exception {
        long start = System.currentTimeMillis();
        while (true) {
            List<String> found = recordsContaining(marker);
            if (found.size() == 1) {
                return found;
            }
            if (found.size() > 1) {
                Assertions.fail("more than one ingestion record for " + marker + " values=" + found);
            }
            if (System.currentTimeMillis() - start > timeoutMillis) {
                Assertions.fail("timed out waiting for ingestion record " + marker);
            }
            Thread.sleep(500L);
        }
    }

    private List<String> recordsContaining(String marker) throws Exception {
        String group = "spindle-kafkadd-it-" + UUID.randomUUID();
        CommandResult read = run(15L,
                "docker", "exec", BROKER_CONTAINER,
                "kafka-console-consumer",
                "--bootstrap-server", BOOTSTRAP,
                "--topic", TOPIC,
                "--from-beginning",
                "--timeout-ms", "4000",
                "--max-messages", "50",
                "--group", group);
        List<String> found = new ArrayList<String>();
        String[] lines = read.stdout.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.contains(marker)) {
                found.add(line);
            }
        }
        Console.log("KafkaDDPublicationIT.kafka.poll",
                "group=" + group + " exit=" + read.exitCode + " matches=" + found.size());
        return found;
    }

    private Workflow buildWorkflow(String marker) {
        Workflow workflow = new Workflow();
        workflow.setName("kafkadd_it_" + System.currentTimeMillis());
        workflow.setDescription("Rebook disrupted passengers");

        Transaction tx = new Transaction();
        tx.setDescription(marker);

        String sql = ""
                + "select decision, reason, code "
                + "from llm "
                + "where factId = '" + PAY_1001 + "' "
                + "and relatedFactIds = '"
                + CUST_2001 + ","
                + PM_3001 + ","
                + RISK_4001 + ","
                + POL_5001 + "' "
                + "control intent = 'decide_payment_capture', "
                + "action = 'determine', "
                + "subject = 'primary_payment_request', "
                + "decision = 'allow_capture', "
                + "basis = 'related_system_facts', "
                + "goal = 'decision'";

        List<Query> queries = new ArrayList<Query>();
        queries.add(query("q1_fetch_options", "Gather viable rebooking options.", sql));
        queries.add(query("q2_rank_and_pick", "Rank options and pick best.", sql));
        queries.add(query("q3_customer_message", "Draft customer message.", sql));

        List<String> commitOrder = new ArrayList<String>();
        commitOrder.add("q1_fetch_options");
        commitOrder.add("q2_rank_and_pick");
        commitOrder.add("q3_customer_message");

        tx.setQueries(queries);
        tx.setCommitOrder(commitOrder);
        workflow.setTransaction(tx);
        return workflow;
    }

    private Query query(String id, String description, String sql) {
        Query query = new Query();
        query.setId(id);
        query.setDescription(description);
        query.setSql(sql);
        return query;
    }

    private Fact payFact(String id, String text) {
        return new Fact(id, text, new HashSet<String>(), "atomic");
    }

    private CommandResult run(long timeoutSeconds, String... command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        Process process = builder.start();
        StreamCapture stdout = new StreamCapture(process.getInputStream());
        StreamCapture stderr = new StreamCapture(process.getErrorStream());
        stdout.start();
        stderr.start();
        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            stdout.join(1000L);
            stderr.join(1000L);
            Assertions.fail("timed out running " + String.join(" ", command));
        }
        stdout.join(1000L);
        stderr.join(1000L);
        return new CommandResult(process.exitValue(), stdout.text(), stderr.text());
    }

    private static final class StreamCapture extends Thread {
        private final java.io.InputStream input;
        private final StringBuilder text = new StringBuilder();

        private StreamCapture(java.io.InputStream input) {
            this.input = input;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                this.text.append(new String(this.input.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }

        private String text() {
            return this.text.toString();
        }
    }

    private static final class CommandResult {
        private final int exitCode;
        private final String stdout;
        private final String stderr;

        private CommandResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }
}
