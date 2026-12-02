package com.neonei.exporter.job;

import com.google.gson.JsonObject;

import java.time.Instant;

public record ExportJob(
        String id, ExportMode mode, State state, String stage, long completed, long total,
        Instant startedAt, Instant finishedAt, long elapsedMs, String outputDir, long diagnosticsCount, String error
) {
    public enum State { RUNNING, SUCCEEDED, FAILED, CANCELLED }

    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("id", id);
        json.addProperty("mode", mode.jsonName());
        json.addProperty("state", state.name());
        json.addProperty("stage", stage);
        json.addProperty("completed", completed);
        json.addProperty("total", total);
        json.addProperty("startedAt", startedAt.toString());
        json.addProperty("finishedAt", finishedAt == null ? null : finishedAt.toString());
        json.addProperty("elapsedMs", elapsedMs);
        json.addProperty("outputDir", outputDir);
        json.addProperty("diagnosticsCount", diagnosticsCount);
        json.addProperty("error", error);
        return json;
    }
}
