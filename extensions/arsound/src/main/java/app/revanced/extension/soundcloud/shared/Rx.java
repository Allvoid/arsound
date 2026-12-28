package app.revanced.extension.soundcloud.shared;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

import app.revanced.extension.shared.Logger;

/**
 * Minimal reflective access to the RxJava 3 copy bundled in SoundCloud.
 * <p>
 * R8 renames most operator methods, so they are found by their unobfuscated operator return
 * classes (for example {@code ObservableFilter}) and parameter types, not by name.
 */
public final class Rx {
    private static final String CORE = "io.reactivex.rxjava3.core.";
    private static final String FUNCTIONS = "io.reactivex.rxjava3.functions.";
    private static final String OPERATORS = "io.reactivex.rxjava3.internal.operators.observable.";

    private Rx() {
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Reflect.type(loader, name);
    }

    @FunctionalInterface
    private interface Body {
        Object apply(Object[] args) throws Throwable;
    }

    /** Implements a single-method RxJava functional interface with a Java lambda. */
    private static Object function(ClassLoader loader, String interfaceName, Body body)
            throws ClassNotFoundException {
        Class<?> type = type(loader, FUNCTIONS + interfaceName);
        return Proxy.newProxyInstance(loader, new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                switch (method.getName()) {
                    case "equals":
                        return proxy == args[0];
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    default:
                        return "Arsound" + interfaceName;
                }
            }
            return body.apply(args);
        });
    }

    private static Method find(Class<?> owner, boolean isStatic, String returnSimpleName, Class<?>... parameters) {
        for (Method method : owner.getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) != isStatic) continue;
            if (!method.getReturnType().getSimpleName().equals(returnSimpleName)) continue;
            if (java.util.Arrays.equals(method.getParameterTypes(), parameters)) return method;
        }
        throw new IllegalStateException("RxJava method not found: " + returnSimpleName);
    }

    private static Object deferIfAvailable(ClassLoader loader, Class<?> observable, Body factory) throws Exception {
        try {
            Class<?> supplier = type(loader, FUNCTIONS + "Supplier");
            Method defer = find(observable, true, "ObservableDefer", supplier);
            return defer.invoke(null, function(loader, "Supplier", factory));
        } catch (Throwable ignored) {
            try {
                return factory.apply(null);
            } catch (Exception ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new RuntimeException(ex);
            }
        }
    }

    /**
     * Emits {@code local} until {@code remote} emits its first item, and {@code remote} from then on.
     * Behaves like {@code merge(local.takeUntil(remote), remote)}, without needing operators R8 removed.
     */
    public static Object localUntilRemote(Object local, Object remote) throws Exception {
        ClassLoader loader = remote.getClass().getClassLoader();
        Class<?> observable = type(loader, CORE + "Observable");
        Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
        Class<?> action = type(loader, FUNCTIONS + "Action");
        Class<?> predicate = type(loader, FUNCTIONS + "Predicate");
        Class<?> source = type(loader, CORE + "ObservableSource");

        return deferIfAvailable(loader, observable, ignored -> {
            java.util.concurrent.atomic.AtomicBoolean remoteEmitted = new java.util.concurrent.atomic.AtomicBoolean();

            Object markRemote = function(loader, "Consumer", args -> {
                remoteEmitted.set(true);
                return null;
            });
            Object ignore = function(loader, "Consumer", args -> null);
            Object noAction = function(loader, "Action", args -> null);
            Object untilRemote = function(loader, "Predicate", args -> !remoteEmitted.get());

            // doOnEach(onNext, onError, onComplete, onAfterTerminate)
            Object markedRemote = find(observable, false, "ObservableDoOnEach", consumer, consumer, action, action)
                    .invoke(remote, markRemote, ignore, noAction, noAction);
            Object filteredLocal = find(observable, false, "ObservableFilter", predicate)
                    .invoke(local, untilRemote);

            return mergeMethod(loader, observable, source).invoke(null, filteredLocal, markedRemote);
        });
    }

    /**
     * The same as {@link #localUntilRemote}, but a failure of {@code remote} after {@code local} has shown something
     * ends the list with what is on screen and reports the failed refresh: the stored list stays instead of turning into an error. With
     * nothing stored, the failure goes on to the screen, which then says so — and a fast remote error does not cancel
     * an in-flight local read.
     */
    public static Object localUntilRemoteKeepingLocal(Object local, Object remote, Consumer<Throwable> stale) throws Exception {
        ClassLoader loader = remote.getClass().getClassLoader();
        Class<?> observable = type(loader, CORE + "Observable");
        Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
        Class<?> action = type(loader, FUNCTIONS + "Action");
        Object empty = type(loader, "io.reactivex.rxjava3.internal.operators.observable.ObservableEmpty")
                .getField("a").get(null);
        // R8 narrowed the return type of Observable.error(Throwable) to the operator class.
        Method error = find(observable, true, "ObservableError", Throwable.class);

        return deferIfAvailable(loader, observable, ignored -> {
            final Object gate = new Object();
            final boolean[] localShown = {false};
            final boolean[] localDone = {false};
            final Throwable[] remoteError = {null};

            Object markLocal = function(loader, "Consumer", args -> {
                synchronized (gate) {
                    localShown[0] = true;
                }
                return null;
            });
            Object onLocalComplete = function(loader, "Action", args -> {
                Throwable pending;
                boolean shown;
                synchronized (gate) {
                    localDone[0] = true;
                    shown = localShown[0];
                    pending = remoteError[0];
                }
                if (pending != null) {
                    if (!shown) throw pending;
                    stale.accept(pending);
                }
                return null;
            });
            Object ignore = function(loader, "Consumer", args -> null);
            Object noAction = function(loader, "Action", args -> null);
            Object markedLocal = find(observable, false, "ObservableDoOnEach", consumer, consumer, action, action)
                    .invoke(local, markLocal, ignore, onLocalComplete, noAction);
            Object resume = function(loader, "Function", args -> {
                Throwable err = args != null && args.length > 0 && args[0] instanceof Throwable
                        ? (Throwable) args[0] : new IllegalStateException("Remote source failed");
                boolean shown;
                synchronized (gate) {
                    shown = localShown[0];
                    if (!shown && !localDone[0]) {
                        remoteError[0] = err;
                        return empty;
                    }
                }
                if (shown) {
                    stale.accept(err);
                    return empty;
                }
                return error.invoke(null, err);
            });
            Object quietRemote = find(observable, false, "ObservableOnErrorNext", type(loader, FUNCTIONS + "Function"))
                    .invoke(remote, resume);
            return localUntilRemote(markedLocal, quietRemote);
        });
    }

    /** {@code Observable.merge(first, second)}: both sources at once, items in the order they come. */
    public static Object merge(Object first, Object second) throws Exception {
        ClassLoader loader = second.getClass().getClassLoader();
        return mergeMethod(loader, type(loader, CORE + "Observable"), type(loader, CORE + "ObservableSource"))
                .invoke(null, first, second);
    }

    /**
     * An Observable that emits {@code value} immediately and never completes, matching SoundCloud's
     * {@code OperatorsKt.a(Observable.just(value))} used by {@code LocalFileAwareTrackRepository.track()}.
     */
    public static Object justNever(ClassLoader loader, Object value) throws Exception {
        Class<?> observable = type(loader, CORE + "Observable");
        Object just = find(observable, true, "ObservableJust", Object.class).invoke(null, value);
        Object never = type(loader, OPERATORS + "ObservableNever").getField("a").get(null);
        return merge(just, never);
    }

    /** A new {@code PublishRelay}: an Observable that emits whatever is passed to {@link #relayAccept}. */
    public static Object newRelay(ClassLoader loader) throws Exception {
        return type(loader, "com.jakewharton.rxrelay3.PublishRelay").getConstructor().newInstance();
    }

    /** Pushes a value into a relay made by {@link #newRelay}, or into SoundCloud's own relay. */
    public static void relayAccept(Object relay, Object value) throws Exception {
        relay.getClass().getMethod("accept", Object.class).invoke(relay, value);
    }

    private static volatile Method merge;

    /**
     * {@code Observable.merge(a, b)}. R8 renamed it, and the name changes between versions; other static
     * (ObservableSource, ObservableSource) methods, such as concat, may sit next to it. Merge is the one that
     * flat-maps both sources: tried with two empty sources, it gives an ObservableFlatMap.
     */
    private static Method mergeMethod(ClassLoader loader, Class<?> observable, Class<?> source) throws Exception {
        Method found = merge;
        if (found != null) return found;
        Object empty = type(loader, OPERATORS + "ObservableEmpty").getField("a").get(null);
        for (Method method : observable.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != observable) continue;
            if (!java.util.Arrays.equals(method.getParameterTypes(), new Class<?>[]{source, source})) continue;
            Object result = method.invoke(null, empty, empty);
            if (result != null && result.getClass().getSimpleName().equals("ObservableFlatMap")) {
                merge = method;
                return method;
            }
        }
        throw new IllegalStateException("RxJava merge not found");
    }

    public static Object mapSingle(Object single, java.util.function.Function<Object, Object> mapper) throws Exception {
        return map(single, "Single", "SingleMap", mapper);
    }

    /** After a successful Single, optionally tries a second Single. A failed retry keeps the original response. */
    public static Object singleWithFallback(Object single, java.util.function.Function<Object, Object> fallback)
            throws Exception {
        ClassLoader loader = single.getClass().getClassLoader();
        Class<?> base = type(loader, CORE + "Single");
        Class<?> functionClass = type(loader, FUNCTIONS + "Function");
        Method just = find(base, true, "SingleJust", Object.class);
        Method resume = find(base, false, "SingleResumeNext", functionClass);
        Object mapper = function(loader, "Function", args -> {
            Object value = args[0];
            Object alternate = fallback.apply(value);
            Object original = just.invoke(null, value);
            if (alternate == null) return original;
            Object onError = function(loader, "Function", error -> {
                Logger.printDebug(() -> "Autoplay: alternate related request failed");
                return original;
            });
            return resume.invoke(alternate, onError);
        });
        return find(base, false, "SingleFlatMap", functionClass).invoke(single, mapper);
    }

    public static Object mapObservable(Object observable, java.util.function.Function<Object, Object> mapper) throws Exception {
        return map(observable, "Observable", "ObservableMap", mapper);
    }

    /** Filters items emitted by an {@code Observable} without relying on R8-obfuscated operator names. */
    public static Object filterObservable(Object observable, java.util.function.Predicate<Object> predicate) throws Exception {
        ClassLoader loader = observable.getClass().getClassLoader();
        Class<?> base = type(loader, CORE + "Observable");
        Class<?> predicateClass = type(loader, FUNCTIONS + "Predicate");
        Object rxPredicate = function(loader, "Predicate", args -> predicate.test(args[0]));
        return find(base, false, "ObservableFilter", predicateClass).invoke(observable, rxPredicate);
    }

    private static Object map(Object source, String baseName, String operatorName,
                              java.util.function.Function<Object, Object> mapper) throws Exception {
        ClassLoader loader = source.getClass().getClassLoader();
        Class<?> base = type(loader, CORE + baseName);
        Class<?> functionClass = type(loader, FUNCTIONS + "Function");
        Object function = function(loader, "Function", args -> mapper.apply(args[0]));
        return find(base, false, operatorName, functionClass).invoke(source, function);
    }

    /**
     * Waits for the first item of an Observable, Single or Maybe.
     *
     * @return The item, or null on error, completion without items or timeout.
     */
    public static Object blockingFirst(Object reactive, long timeout, java.util.concurrent.TimeUnit unit) throws Exception {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Object> result = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Object> disposable = new java.util.concurrent.atomic.AtomicReference<>();

        ClassLoader loader = reactive.getClass().getClassLoader();
        Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
        Object onItem = function(loader, "Consumer", args -> {
            result.compareAndSet(null, args[0]);
            latch.countDown();
            return null;
        });
        Object onError = function(loader, "Consumer", args -> {
            latch.countDown();
            return null;
        });

        for (Method method : reactive.getClass().getMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getName().equals("subscribe") && parameters.length == 2
                    && parameters[0] == consumer && parameters[1] == consumer) {
                disposable.set(method.invoke(reactive, onItem, onError));
                break;
            }
        }
        latch.await(timeout, unit);

        Object subscription = disposable.get();
        if (subscription != null) {
            try {
                subscription.getClass().getMethod("dispose").invoke(subscription);
            } catch (Exception ignored) {
            }
        }
        return result.get();
    }

    /**
     * Waits up to the timeout for the first item of a Single (or Maybe, Observable), like {@link #blockingFirst}, but
     * does not give up on the source when the time runs out: {@code onEnd} runs once the source has answered (item
     * or error), even long after the wait ended. For work that cannot be stopped, such as a read of a file in native
     * code, whose end must be known before the next one starts.
     *
     * @return The item, or null on error, completion without items or timeout.
     */
    public static Object firstWithin(Object reactive, long timeout, java.util.concurrent.TimeUnit unit, Runnable onEnd)
            throws Exception {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Object> result = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean ended = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable end = () -> {
            if (ended.compareAndSet(false, true)) onEnd.run();
        };
        ClassLoader loader = reactive.getClass().getClassLoader();
        Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
        Object onItem = function(loader, "Consumer", args -> {
            result.compareAndSet(null, args[0]);
            latch.countDown();
            end.run();
            return null;
        });
        Object onError = function(loader, "Consumer", args -> {
            latch.countDown();
            end.run();
            return null;
        });
        boolean subscribed = false;
        try {
            for (Method method : reactive.getClass().getMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (method.getName().equals("subscribe") && parameters.length == 2
                        && parameters[0] == consumer && parameters[1] == consumer) {
                    method.invoke(reactive, onItem, onError);
                    subscribed = true;
                    break;
                }
            }
        } finally {
            if (!subscribed) end.run();
        }
        latch.await(timeout, unit);
        return result.get();
    }

    /**
     * Waits for a Completable to finish. Not {@link #blockingFirst}: a Completable has no item, and its
     * {@code subscribe} takes an action instead of a consumer for the end.
     *
     * @return Null when it completed; the error when it failed or the time ran out.
     */
    public static Throwable awaitCompletable(Object completable, long timeout, java.util.concurrent.TimeUnit unit) throws Exception {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();

        ClassLoader loader = completable.getClass().getClassLoader();
        Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
        Class<?> action = type(loader, FUNCTIONS + "Action");
        Object onComplete = function(loader, "Action", args -> {
            latch.countDown();
            return null;
        });
        Object onError = function(loader, "Consumer", args -> {
            Throwable error = args != null && args.length == 1 && args[0] instanceof Throwable
                    ? (Throwable) args[0] : new IllegalStateException("Completable failed");
            failure.compareAndSet(null, error);
            latch.countDown();
            return null;
        });

        for (Method method : completable.getClass().getMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getName().equals("subscribe") && parameters.length == 2
                    && parameters[0] == action && parameters[1] == consumer) {
                method.invoke(completable, onComplete, onError);
                // Not disposed when the time runs out: a write that is under way should finish, not stop half way.
                return latch.await(timeout, unit) ? failure.get() : new java.util.concurrent.TimeoutException("Completable timed out");
            }
        }
        throw new IllegalStateException("subscribe(onComplete, onError) not found on " + completable.getClass());
    }

    /** Subscribes to a Completable, Single or Observable and ignores its result and errors. */
    public static void subscribeIgnoringErrors(Object reactive, Consumer<Throwable> onError) {
        try {
            ClassLoader loader = reactive.getClass().getClassLoader();
            Class<?> consumer = type(loader, FUNCTIONS + "Consumer");
            Object errorConsumer = function(loader, "Consumer", args -> {
                if (args != null && args.length == 1 && args[0] instanceof Throwable) onError.accept((Throwable) args[0]);
                return null;
            });

            for (Method method : reactive.getClass().getMethods()) {
                if (!method.getName().equals("subscribe")) continue;
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length != 2 || parameters[1] != consumer) continue;

                Object first = parameters[0] == consumer
                        ? function(loader, "Consumer", args -> null)
                        : function(loader, "Action", args -> null);
                method.invoke(reactive, first, errorConsumer);
                return;
            }
            throw new IllegalStateException("subscribe(onSuccess, onError) not found on " + reactive.getClass());
        } catch (Exception ex) {
            Logger.printException(() -> "Could not subscribe", ex);
            onError.accept(ex);
        }
    }
}
