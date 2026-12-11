package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A test of {@link ConnectorPod}'s pod: every class so annotated shares one Spring context, since
 * all of what makes one is here and nothing in the class adds to it. The pod's audit log is a spy,
 * which a test injects as {@link AuditLog} to fill its buffer.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = ConnectorPod.Initializer.class)
@Import(ConnectorPod.Spans.class)
@MockitoSpyBean(types = AuditLog.class)
@ExtendWith(OutputCaptureExtension.class)
public @interface ConnectorPodTest {}
