package io.opentrace.core;

import io.opentrace.core.exporter.SpanExporter;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OpenTraceBuilderTest{

    @Test
    void reEnablingExporterRetainsConfiguredExporter(){
        AtomicInteger exportCalls=new AtomicInteger();
        SpanExporter exporter=traces->exportCalls.incrementAndGet();
        OpenTrace trace=new OpenTraceBuilder()
            .batchSize(1)
            .exporter(exporter)
            .disableExporter()
            .enableExporter()
            .build();
        try{
            trace.startRoot("test-root");
            trace.endRoot();
            awaitExport(exportCalls);
            assertEquals(1,exportCalls.get());
        }finally{
            trace.shutdown();
        }
    }

    @Test
    void disablingExporterPreventsExport(){
        AtomicInteger exportCalls=new AtomicInteger();
        SpanExporter exporter=traces->exportCalls.incrementAndGet();
        OpenTrace trace=new OpenTraceBuilder()
            .exporter(exporter)
            .disableExporter()
            .build();
        try{
            trace.startRoot("test-root");
            trace.endRoot();
            assertEquals(0,exportCalls.get());
        }finally{
            trace.shutdown();
        }
    }

    @Test
    void exporterCannotBeChangedWhileDisabled(){
        OpenTraceBuilder builder=new OpenTraceBuilder()
            .disableExporter();
        assertThrows(
            IllegalStateException.class,
            ()->builder.exporter(traces->{})
        );
    }

    private void awaitExport(AtomicInteger exportCalls){
        long deadline=System.currentTimeMillis()+2000;
        while(exportCalls.get()==0&&System.currentTimeMillis()<deadline){
            try{
                Thread.sleep(10);
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for exporter");
            }
        }
    }
}