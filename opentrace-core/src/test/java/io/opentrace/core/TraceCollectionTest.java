package io.opentrace.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TraceCollectionTest{

    private Trace createTrace(){
        return new Trace(
            TraceId.fromLong(1),
            List.of(),
            new NameRegistry(100),
            new Resource(Map.of("service.name","test"))
        );
    }

    @Test
    void constructorDefensivelyCopiesTraceList(){
        Trace trace=createTrace();
        List<Trace> source=new ArrayList<>();
        source.add(trace);
        TraceCollection collection=new TraceCollection(source);
        source.clear();
        assertTrue(collection.toString().contains(trace.traceId.toHex()));
    }

    @Test
    void constructorRejectsNullTraceList(){
        assertThrows(
            NullPointerException.class,
            ()->new TraceCollection(null)
        );
    }
}
