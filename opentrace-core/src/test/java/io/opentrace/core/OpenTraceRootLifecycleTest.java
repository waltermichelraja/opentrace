package io.opentrace.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenTraceRootLifecycleTest{

    @Test
    void startRootRejectsNestedRootWithoutReplacingActiveTrace(){
        var tracer=OpenTrace.builder()
            .disableExporter()
            .build();
        try{
            try(var root=tracer.root("first-root")){
                long originalRootSpanId=tracer.currentContext().getParentSpanId();
                TraceId originalTraceId=tracer.currentContext().getTraceId();
                assertThrows(
                    IllegalStateException.class,
                    ()->tracer.startRoot("second-root")
                );
                assertEquals(
                    originalTraceId,
                    tracer.currentContext().getTraceId()
                );
                assertEquals(
                    originalRootSpanId,
                    tracer.currentContext().getParentSpanId()
                );
            }
            assertEquals(1,tracer.getTraceList().size());
            Trace trace=tracer.getTraceList().get(0);
            assertEquals(
                "first-root",
                trace.resolveName(trace.getRoot().getNameId())
            );
        }finally{
            tracer.shutdown();
        }
    }
}