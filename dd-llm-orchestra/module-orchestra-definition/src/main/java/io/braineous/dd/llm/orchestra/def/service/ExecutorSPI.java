package io.braineous.dd.llm.orchestra.def.service;

import io.braineous.dd.llm.orchestra.def.model.ExecutionResult;
import io.braineous.dd.llm.orchestra.def.model.Workflow;
import io.braineous.dd.llm.transaction.model.TxExecutionResult;

import java.util.Map;

public interface ExecutorSPI {

    ExecutionResult executeTransaction(
            Workflow workflow,
            Map<String, Object> input);

    TxExecutionResult executeCognitiveTransaction(
            Workflow workflow,
            Map<String, Object> input);

    String getWorkflowStatus(String executionId);
}
