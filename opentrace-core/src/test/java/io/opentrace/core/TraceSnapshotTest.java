
package io.opentrace.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TraceSnapshotTest{
    private Trace createTrace(List<Span> spans){
        return new Trace(
            TraceId.fromLong(1),
            spans,
            new NameRegistry(100),
            new Resource(Map.of("service.name","test"))
        );
    }

    @Test
    void constructorDefensivelyCopiesSpanList(){
        Span original=new Span();
        List<Span> source=new ArrayList<>();
        source.add(original);
        Trace trace=createTrace(source);
        source.clear();
        assertEquals(1,trace.spans.size());
        assertSame(original,trace.spans.get(0));
    }

    @Test
    void exposedSpanListIsImmutable(){
        Span span=new Span();
        Trace trace=createTrace(new ArrayList<>(List.of(span)));
        assertThrows(
            UnsupportedOperationException.class,
            ()->trace.spans.add(new Span())
        );
    }
}
