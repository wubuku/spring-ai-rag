package com.springairag.core.tenant;

import com.springairag.core.config.AsyncConfig;
import com.springairag.core.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * RAG-REG-01：BPP 时序与 STRICT DataSource 包装断言。
 *
 * <p>构造 AsyncConfig 不得触发 TenantDirectory/DataSource；BPP 必须最高优先级；
 * STRICT 生产守卫在 DataSource 未包装时必须拒绝启动。</p>
 */
class TenantStrictDataSourceWiringTest {

    private static <T> ObjectProvider<T> providerOf(T value) {
        @SuppressWarnings("unchecked")
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(value);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void scheduledBppIsStaticInfrastructureAndUsesLazyProviders() throws Exception {
        Method method = AsyncConfig.class.getDeclaredMethod("scheduledTraceMdcPostProcessor",
                ObjectProvider.class, ObjectProvider.class);
        assertTrue(Modifier.isStatic(method.getModifiers()),
                "BPP 必须是 static，避免实例化 AsyncConfig 时提前触发构造器依赖");
        assertTrue(Modifier.isPublic(method.getModifiers()));
        assertEquals(BeanPostProcessor.class, method.getReturnType());

        RagProperties props = new RagProperties();
        ObjectProvider<RagProperties> propsProvider = providerOf(props);
        ObjectProvider<TenantDirectory> directoryProvider = providerOf(
                (TenantDirectory) () -> List.of("t1"));
        BeanPostProcessor bpp = AsyncConfig.scheduledTraceMdcPostProcessor(
                propsProvider, directoryProvider);

        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        bpp.postProcessBeforeInitialization(scheduler, "taskScheduler");
        scheduler.destroy();
    }

    @Test
    void scheduledBppIgnoresOrdinaryBeansWithoutResolvingProviders() {
        @SuppressWarnings("unchecked")
        ObjectProvider<RagProperties> propsProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<TenantDirectory> directoryProvider = mock(ObjectProvider.class);
        BeanPostProcessor bpp = AsyncConfig.scheduledTraceMdcPostProcessor(
                propsProvider, directoryProvider);

        Object ordinaryBean = new Object();
        assertEquals(ordinaryBean,
                bpp.postProcessBeforeInitialization(ordinaryBean, "messageSourceConfig"));
        verifyNoInteractions(propsProvider, directoryProvider);
    }

    @Test
    void dataSourceBppRunsFirst() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE,
                new TenantDataSourceBeanPostProcessor().getOrder());
    }

    @Test
    void strictGuardRejectsUnwrappedDataSource() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataSource raw = mock(DataSource.class);
        when(jdbc.getDataSource()).thenReturn(raw);
        TenantModeGuard guard = new TenantModeGuard(jdbc,
                () -> { }, providerOf(null), true);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.verify(TenantMode.STRICT));
        assertTrue(ex.getMessage().contains("TenantGucDataSource"));
    }

    @Test
    void strictGuardAcceptsWrappedDataSource() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataSource wrapped = new TenantGucDataSource(mock(DataSource.class));
        when(jdbc.getDataSource()).thenReturn(wrapped);
        TenantModeGuard guard = new TenantModeGuard(jdbc,
                () -> { }, providerOf(null), true);

        guard.verify(TenantMode.STRICT);
        assertInstanceOf(TenantGucDataSource.class, jdbc.getDataSource());
    }

    @Test
    void legacyGuardConstructorsKeepCompatibility() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(null);
        TenantModeGuard oldGuard = new TenantModeGuard(jdbc, () -> { });
        oldGuard.verify(TenantMode.STRICT);
    }
}
