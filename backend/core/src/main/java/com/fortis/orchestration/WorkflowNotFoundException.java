package com.fortis.orchestration;

/** The run does not exist or belongs to another user (both are a 404: never reveal which). */
public class WorkflowNotFoundException extends RuntimeException {
    public WorkflowNotFoundException() {
        super("workflow run not found");
    }
}
