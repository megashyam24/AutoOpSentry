package com.autoopsentry.backend.model;

public class WorkflowFailureEvent {

    private String workflow;
    private String executionId;
    private String node;
    private String error;

    public WorkflowFailureEvent() {
    }

    public WorkflowFailureEvent(
            String workflow,
            String executionId,
            String node,
            String error) {
        this.workflow = workflow;
        this.executionId = executionId;
        this.node = node;
        this.error = error;
    }

    public String getWorkflow() {
        return workflow;
    }

    public void setWorkflow(String workflow) {
        this.workflow = workflow;
    }

    public String getExecutionId() {
        return executionId;
    }

    public void setExecutionId(String executionId) {
        this.executionId = executionId;
    }

    public String getNode() {
        return node;
    }

    public void setNode(String node) {
        this.node = node;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    @Override
    public String toString() {
        return "WorkflowFailureEvent{" +
                "workflow='" + workflow + '\'' +
                ", executionId='" + executionId + '\'' +
                ", node='" + node + '\'' +
                ", error='" + error + '\'' +
                '}';
    }
}