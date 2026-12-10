package com.bledf.app.util;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Runs {@link #process} on a single daemon worker thread and posts finished results to the UI.
 */
public final class ResultPipeline<Raw, Result> {

    private final Function<Raw, Result> process;
    private final Consumer<Runnable> publishToUi;
    private final Consumer<Result> deliver;
    private final BlockingQueue<Raw> queue = new LinkedBlockingQueue<>();
    private final Thread worker;
    private volatile boolean closed;

    public ResultPipeline(
            String workerName,
            Function<Raw, Result> process,
            Consumer<Runnable> publishToUi,
            Consumer<Result> deliver
    ) {
        this.process = process;
        this.publishToUi = publishToUi;
        this.deliver = deliver;
        worker = new Thread(this::runWorker, workerName);
        worker.setDaemon(true);
        worker.start();
    }

    public void submit(Raw raw) {
        if (closed) {
            return;
        }
        queue.offer(raw);
    }

    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.interrupt();
        try {
            worker.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runWorker() {
        while (true) {
            try {
                if (closed && queue.isEmpty()) {
                    break;
                }
                Raw raw = queue.poll(100L, TimeUnit.MILLISECONDS);
                if (raw == null) {
                    continue;
                }
                Result result;
                try {
                    result = process.apply(raw);
                } catch (Exception ignored) {
                    continue;
                }
                if (result != null) {
                    publishToUi.accept(() -> deliver.accept(result));
                }
            } catch (InterruptedException e) {
                if (closed && queue.isEmpty()) {
                    break;
                }
            }
        }
    }
}