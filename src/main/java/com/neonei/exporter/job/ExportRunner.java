package com.neonei.exporter.job;

/** Runs on the export worker. Use the context for work that belongs on a client tick. */
@FunctionalInterface
public interface ExportRunner {
    void run(ExportContext ctx) throws Exception;
}
