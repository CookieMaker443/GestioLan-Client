package it.cookie.utils.network.managers;

import java.util.Objects;
import java.util.concurrent.Executor;

/** Punto unico in cui sta il thread della UI. Lo imposta il progetto che ha la UI. */
public final class UiExecutor {

    private static volatile Executor executor;   // volatile: scritto all'avvio, letto dai thread di rete

    private UiExecutor() {}

    /** Da chiamare una sola volta in App.java: UiExecutor.set(Platform::runLater); */
    public static void set(Executor e) {
        executor = Objects.requireNonNull(e);
    }

    /** Restituisce l'executor, o lancia un errore esplicito se non è stato impostato. */
    public static Executor get() {
        Executor e = executor;
        if (e == null) {
            throw new IllegalStateException("UiExecutor non impostato: chiama UiExecutor.set(...) all'avvio");
        }
        return e;
    }
}