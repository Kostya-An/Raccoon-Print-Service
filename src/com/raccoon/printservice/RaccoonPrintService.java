package com.raccoon.printservice;

import android.print.PrintJobId;
import android.os.Handler;
import android.os.Looper;
import android.printservice.PrintJob;
import android.printservice.PrintService;
import android.printservice.PrinterDiscoverySession;
import android.util.Log;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Android print plugin that turns queued documents into URF and sends them over IPP. */
public class RaccoonPrintService extends PrintService {

    private static final String TAG = "RaccoonPrint";

    private ExecutorService executor;
    private final Map<PrintJobId, Boolean> cancelFlags = new ConcurrentHashMap<>();

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "RaccoonPrintWorker");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            }
        });
    }

    @Override
    public void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }

    @Override
    protected PrinterDiscoverySession onCreatePrinterDiscoverySession() {
        return new RaccoonDiscoverySession(this);
    }

    @Override
    protected void onPrintJobQueued(final PrintJob printJob) {
        // PrintJob.start() must be called on the main thread; the queued job callback already runs there.
        if (!printJob.start()) {
            return;
        }
        cancelFlags.put(printJob.getId(), Boolean.FALSE);
        try {
            executor.execute(new PrintJobProcessor(this, printJob));
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "executor rejected job", e);
            try {
                printJob.fail("Сервис печати остановлен");
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onRequestCancelPrintJob(PrintJob printJob) {
        cancelFlags.put(printJob.getId(), Boolean.TRUE);
        try {
            printJob.cancel();
        } catch (Exception e) {
            Log.w(TAG, "cancel failed", e);
        }
    }

    boolean isJobCancelled(PrintJobId id) {
        Boolean flag = cancelFlags.get(id);
        return flag != null && flag;
    }

    void clearCancel(PrintJobId id) {
        cancelFlags.remove(id);
    }
}
