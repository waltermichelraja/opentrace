package io.opentrace.core;

import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

import io.opentrace.core.metrics.SpanMetricsCollector;
import io.opentrace.core.sampling.Sampler;
import io.opentrace.core.processor.BatchSpanProcessor;
import io.opentrace.core.processor.ExportStats;
import io.opentrace.core.processor.SpanProcessor;

public final class OpenTrace{
    private final IdGenerator idGenerator=new IdGenerator();
    private final NameRegistry nameRegistry;
    private final ThreadLocal<TraceState> current=new ThreadLocal<>();
    private final TraceStore store;
    private final Sampler sampler;
    private final Resource resource;
    private final List<SpanProcessor> processors=new java.util.concurrent.CopyOnWriteArrayList<>();
    private final BatchSpanProcessor batchProcessor;

    OpenTrace(OpenTraceConfig config){
        this.store=new TraceStore(config.maxStoredTraces);
        this.nameRegistry=new NameRegistry(config.maxSpanNames);
        this.sampler=config.sampler;
        this.resource=config.resource;
        if(config.exporter!=null && config.exportEnabled){
            batchProcessor=new BatchSpanProcessor(
                config.batchSize,
                config.queueCapacity,
                config.exporter
            );
            processors.add(batchProcessor);
        }else{
            batchProcessor=null;
        }
    }

    public static OpenTraceBuilder builder(){
        return new OpenTraceBuilder();
    }

    public void startRoot(String name){
        if(current.get()!=null){
            throw new IllegalStateException("root span already active in this thread");
        }
        if(!sampler.shouldSample()){
            current.remove();
            return;
        }
        TraceId traceId=idGenerator.nextTraceId();
        TraceState state=new TraceState(
            traceId,
            new ConcurrentLinkedQueue<>(),
            new ConcurrentHashMap<>()
        );
        current.set(state);
        startSpan(name);
    }

    public Span startSpan(String name){
        TraceState state=current.get();
        if(state==null){return null;}
        Span span=new Span();
        span.spanId=idGenerator.nextSpanId();
        span.parentSpanId=state.stack.isEmpty()?0:state.stack.peek().spanId;
        span.start();
        span.nameId=nameRegistry.id(name);
        state.stack.push(span);
        return span;
    }

    public void endSpan(){
        TraceState state=current.get();
        if(state==null||state.stack.isEmpty()){return;}
        Span span=state.stack.pop();
        span.finish();
        state.spans.add(span);
    }

    void endSpan(Span target){
        TraceState state=current.get();
        if(state==null||target==null){return;}

        if(state.stack.remove(target)){
            target.finish();
            state.spans.add(target);
        }
    }

    public void endRoot(){
        endRoot(current.get());
    }

    void endRoot(TraceState state){
        if(state==null){
            return;
        }
        while(!state.stack.isEmpty()){
            Span span=state.stack.pop();
            span.finish();
            state.spans.add(span);
        }
        state.rootEnded=true;
        if(current.get()==state){
            current.remove();
        }
        completeIfReady(state);
    }

    void completeIfReady(TraceState state){
        if(state==null||!state.rootEnded){
            return;
        }
        synchronized(state){
            if(state.completed.get()
                ||state.pendingAsyncSpans.get()!=0){
                return;
            }
            if(!state.completed.compareAndSet(false,true)){
                return;
            }
            Trace trace=new Trace(
                state.traceId,
                new java.util.ArrayList<>(state.spans),
                nameRegistry,
                resource
            );
            for(SpanProcessor processor:processors){
                if(processor!=null){
                    processor.onEnd(trace);
                }
            }
            store.record(trace);
        }
    }

    public SpanScope span(String name){
        Span span=startSpan(name);
        return new SpanScope(this, span);
    }

    public AsyncSpanScope asyncSpan(String name){
        TraceState state=current.get();
        if(state==null){
            return new AsyncSpanScope(this,null,null);
        }
        Span parent=state.stack.peek();
        Span span=new Span();
        span.spanId=idGenerator.nextSpanId();
        span.parentSpanId=parent==null?0:parent.spanId;
        span.start();
        span.nameId=nameRegistry.id(name);
        state.pendingAsyncSpans.incrementAndGet();
        return new AsyncSpanScope(this,state,span);
    }

    public RootScope root(String name){
        if(current.get()!=null){
            throw new IllegalStateException("root span already active in this thread");
        }
        startRoot(name);
        TraceState state=current.get();
        Span span=currentRootSpan(state);
        return new RootScope(this,state,span);
    }

    public RootScope root(String name,OpenTraceContext incoming){
        if(current.get()!=null){
            throw new IllegalStateException("root span already active in this thread");
        }
        if(incoming==null){
            startRoot(name);
            TraceState state=current.get();
            return new RootScope(this,state,currentRootSpan(state));
        }
        if(!sampler.shouldSample()){
            current.remove();
            return new RootScope(this,null,null);
        }
        TraceState state=new TraceState(
            incoming.getTraceId(),
            new ConcurrentLinkedQueue<>(),
            new ConcurrentHashMap<>(incoming.getBaggage())
        );
        current.set(state);
        Span span=new Span();
        span.spanId=idGenerator.nextSpanId();
        span.parentSpanId=incoming.getParentSpanId();
        span.start();
        span.nameId=nameRegistry.id(name);
        state.stack.push(span);
        return new RootScope(this,state,span);
    }

    private Span currentRootSpan(TraceState state){
        return state==null||state.stack.isEmpty()?null:state.stack.peek();
    }

    void makeCurrent(TraceState state){
        if(state==null){
            return;
        }
        TraceState existing=current.get();
        if(existing!=null&&existing!=state){
            throw new IllegalStateException("another trace is already active in this thread");
        }
        current.set(state);
    }

    void detach(TraceState state){
        if(state!=null&&current.get()==state){
            current.remove();
        }
    }

    public OpenTraceContext currentContext(){
        TraceState state=current.get();
        if(state==null){return null;}
        long parentSpanId=state.stack.isEmpty()?0:state.stack.peek().spanId;
        return new OpenTraceContext(state.traceId, parentSpanId, new HashMap<>(state.baggage));
    }

    public void trace(String name, Runnable block){
        Span span=startSpan(name);
        try{
            block.run();
        }catch(Throwable t){
            if(span!=null){
                span.status=SpanStatus.ERROR;
                span.errorType=t.getClass().getSimpleName();
                span.errorMessage=t.getMessage();
            }
            throw t;
        }finally{endSpan();}
    }

    public <T> T trace(String name, java.util.function.Supplier<T> block){
        Span span=startSpan(name);
        try{
            return block.get();
        }catch(Throwable t){
            if(span!=null){
                span.status=SpanStatus.ERROR;
                span.errorType=t.getClass().getSimpleName();
                span.errorMessage=t.getMessage();
            }
            throw t;
        }finally{endSpan();}
    }

    public java.util.Map<String,String> inject(OpenTraceContext ctx){
        if(ctx==null){return java.util.Collections.emptyMap();}
        java.util.Map<String,String> map=new java.util.HashMap<>();
        map.put(
            io.opentrace.core.propagation.OpenTraceHeaders.TRACE_ID,
            ctx.getTraceId().toHex());
        map.put(
            io.opentrace.core.propagation.OpenTraceHeaders.PARENT_ID,
            String.valueOf(ctx.getParentSpanId()));
        if(ctx.getTraceId().isValid() && ctx.getParentSpanId()!=0){
            map.put(
                io.opentrace.core.propagation.OpenTraceHeaders.TRACEPARENT,
                io.opentrace.core.propagation.Traceparent.of(ctx.getTraceId(),ctx.getParentSpanId(),true).toHeader());
        }
        for(Map.Entry<String,String> e: ctx.getBaggage().entrySet()){
            map.put("ot-baggage-"+e.getKey(), e.getValue());
        }
        return map;
    }

    public OpenTraceContext extract(Map<String,String> headers){
        if(headers==null){return null;}
        String traceparent=null;
        String traceId=null;
        String parentId=null;
        Map<String,String> baggage=new HashMap<>();
        for(Map.Entry<String,String> e:headers.entrySet()){
            if(e.getKey()==null){continue;}
            String key=e.getKey().toLowerCase(java.util.Locale.ROOT);
            if(key.equals(io.opentrace.core.propagation.OpenTraceHeaders.TRACEPARENT)){traceparent=e.getValue();}
            else if(key.equals(io.opentrace.core.propagation.OpenTraceHeaders.TRACE_ID)){traceId=e.getValue();}
            else if(key.equals(io.opentrace.core.propagation.OpenTraceHeaders.PARENT_ID)){parentId=e.getValue();}
            else if(key.startsWith("ot-baggage-")){baggage.put(key.substring(11), e.getValue());}
        }
        if(traceparent!=null){
            io.opentrace.core.propagation.Traceparent tp=io.opentrace.core.propagation.Traceparent.tryParse(traceparent.trim());
            if(tp!=null){return new OpenTraceContext(tp.traceId(),tp.parentSpanId(),baggage);}
        }
        return extractLegacy(traceId,parentId,baggage);
    }

    private static OpenTraceContext extractLegacy(String traceId,String parentId,Map<String,String> baggage){
        if(traceId==null){return null;}
        TraceId tid=TraceId.tryFromHex(traceId.trim());
        if(tid==null){
            try{tid=TraceId.fromLong(Long.parseLong(traceId.trim()));}
            catch(NumberFormatException e){return null;}
        }
        if(!tid.isValid()){return null;}
        long pid;
        try{pid=parentId==null?0:Long.parseLong(parentId.trim());}
        catch(NumberFormatException e){return null;}
        return new OpenTraceContext(tid,pid,baggage);
    }


    public Runnable wrap(Runnable task){
        TraceState captured=current.get();
        return ()->{
            if(captured==null){
                TraceState previous=current.get();
                current.remove();
                try{
                    task.run();
                }finally{
                    if(previous==null){
                        current.remove();
                    }else{
                        current.set(previous);
                    }
                }
                return;
            }
            TraceState childState=new TraceState(captured.traceId, captured.spans, new ConcurrentHashMap<>(captured.baggage));
            if(!captured.stack.isEmpty()){
                Span syntheticParent=new Span();
                syntheticParent.spanId=captured.stack.peek().spanId;
                childState.stack.push(syntheticParent);
            }
            TraceState previous=current.get();
            current.set(childState);
            try{task.run();}
            finally{
                if(previous==null){
                    current.remove();
                }else{
                    current.set(previous);
                }
            }
        };
    }

        public <T>Supplier<T> wrapSupplier(Supplier<T> task){
        TraceState captured=current.get();
        return ()->{
            if(captured==null){
                TraceState previous=current.get();
                current.remove();
                try{
                    return task.get();
                }finally{
                    if(previous==null){
                        current.remove();
                    }else{
                        current.set(previous);
                    }
                }
            }
            TraceState childState=new TraceState(captured.traceId, captured.spans, new ConcurrentHashMap<>(captured.baggage));
            if(!captured.stack.isEmpty()){
                Span syntheticParent=new Span();
                syntheticParent.spanId=captured.stack.peek().spanId;
                childState.stack.push(syntheticParent);
            }
            TraceState previous=current.get();
            current.set(childState);
            try{return task.get();}
            finally{
                if(previous==null){
                    current.remove();
                }else{
                    current.set(previous);
                }
            }
        };
    }

    public java.util.concurrent.Executor wrapExecutor(java.util.concurrent.Executor delegate){
        return command->{
            Runnable wrapped=wrap(command);
            delegate.execute(wrapped);
        };
    }

    public java.util.concurrent.ExecutorService wrapExecutorService(java.util.concurrent.ExecutorService delegate){
        return new java.util.concurrent.AbstractExecutorService(){
            @Override
            public void shutdown(){delegate.shutdown();}

            @Override
            public java.util.List<Runnable> shutdownNow(){return delegate.shutdownNow();}

            @Override
            public boolean isShutdown(){return delegate.isShutdown();}

            @Override
            public boolean isTerminated(){return delegate.isTerminated();}

            @Override
            public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit)throws InterruptedException{
                return delegate.awaitTermination(timeout, unit);
            }

            @Override
            public void execute(Runnable command){
                delegate.execute(wrap(command));
            }
        };
    }

    public void putBaggage(String key, String value){
        TraceState state=current.get();
        if(state!=null){state.baggage.put(key, value);}
    }

    public String getBaggage(String key){
        TraceState state=current.get();
        if(state==null){return null;}
        return state.baggage.get(key);
    }

    public java.util.Map<String,String> getAllBaggage(){
        TraceState state=current.get();
        if(state==null){return java.util.Collections.emptyMap();}
        return java.util.Collections.unmodifiableMap(new HashMap<>(state.baggage));
    }

    public List<Trace> getTraceList(){
        return java.util.Collections.unmodifiableList(store.getCompletedTraces());
    }

    public TraceCollection getTraces(){
        return new TraceCollection(store.getCompletedTraces());
    }

    public ExportStats getExportStats(){
        return batchProcessor==null?new ExportStats(0,0,0):batchProcessor.stats();
    }

    public SpanMetricsCollector getMetrics(){
        return store.getMetrics();
    }

    public void addProcessor(SpanProcessor processor){
        if(processor!=null){processors.add(processor);}
    }

    public void shutdown(){
        for(SpanProcessor processor: processors){processor.shutdown();}
    }
}