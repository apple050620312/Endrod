package lightcone.plugin;

import java.util.function.Supplier;

/**
 * 排隊的外掛建立的 {@link ThreadLocal}（{@link PaperView#rewrite} 會換成這個類別）。外掛在主執行緒上存的資料，換到別的區域
 * 執行時也要讀得到，所以當主執行緒的執行緒共用同一份；其他執行緒照舊各自一份。
 */
public class MainThreadLocal<T> extends ThreadLocal<T> {

    private static final Object UNSET = new Object();

    /** 主執行緒的那一份。只有持有權杖的執行緒會存取，交接權杖時一併看得到。 */
    private Object shared = UNSET;

    public MainThreadLocal() {}

    /** 取代 {@link ThreadLocal#withInitial}。 */
    public static <S> ThreadLocal<S> withInitial(final Supplier<? extends S> supplier) {
        java.util.Objects.requireNonNull(supplier);
        return new MainThreadLocal<>() {
            @Override
            protected S initialValue() {
                return supplier.get();
            }
        };
    }

    @Override
    @SuppressWarnings("unchecked")
    public T get() {
        if (!MainThread.isCurrent()) {
            return super.get();
        }
        if (this.shared == UNSET) {
            this.shared = this.initialValue();
        }
        return (T)this.shared;
    }

    @Override
    public void set(final T value) {
        if (MainThread.isCurrent()) {
            this.shared = value;
        } else {
            super.set(value);
        }
    }

    @Override
    public void remove() {
        if (MainThread.isCurrent()) {
            this.shared = UNSET;
        } else {
            super.remove();
        }
    }

    /**
     * 取代 {@link InheritableThreadLocal}。新執行緒繼承的是建立它的那條真正的執行緒的值，所以主執行緒的值也要在那裡留一份；
     * 在別的區域設定、之後沒有讀過就建立執行緒的話仍然繼承不到。
     */
    public static class Inheritable<T> extends InheritableThreadLocal<T> {

        private Object shared = UNSET;

        public Inheritable() {}

        @Override
        @SuppressWarnings("unchecked")
        public T get() {
            if (!MainThread.isCurrent()) {
                return super.get();
            }
            if (this.shared == UNSET) {
                this.shared = this.initialValue();
            }
            super.set((T)this.shared);
            return (T)this.shared;
        }

        @Override
        public void set(final T value) {
            if (MainThread.isCurrent()) {
                this.shared = value;
            }
            super.set(value);
        }

        @Override
        public void remove() {
            if (MainThread.isCurrent()) {
                this.shared = UNSET;
            }
            super.remove();
        }
    }
}
