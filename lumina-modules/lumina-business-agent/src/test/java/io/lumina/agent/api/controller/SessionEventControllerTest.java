package io.lumina.agent.api.controller;

import io.lumina.agent.api.vo.SessionContextVO;
import io.lumina.agent.api.vo.SessionEventVO;
import io.lumina.agent.api.vo.SessionRunVO;
import io.lumina.agent.service.SessionJournalService;
import io.lumina.common.annotation.RequirePermission;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SessionEventController 单元测试
 *
 * <p>事件里带着完整的模型输入（系统提示词、用户数据、工具结果）：三个端点都是只读，但与推理链同级，
 * 一律要求 agent:trace；ID 参数必填且有长度上限。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class SessionEventControllerTest {

    @Mock
    private SessionJournalService sessionJournalService;

    @InjectMocks
    private SessionEventController controller;

    @Test
    void listRunsDelegatesToService() {
        List<SessionRunVO> runs = List.of(new SessionRunVO());
        when(sessionJournalService.listRuns("turn-1")).thenReturn(runs);

        assertThat(controller.listRuns("turn-1").getData()).isSameAs(runs);
        verify(sessionJournalService).listRuns("turn-1");
    }

    @Test
    void listEventsDelegatesToService() {
        List<SessionEventVO> events = List.of(new SessionEventVO());
        when(sessionJournalService.listEvents("run-1")).thenReturn(events);

        assertThat(controller.listEvents("run-1").getData()).isSameAs(events);
    }

    @Test
    void projectDelegatesToService() {
        SessionContextVO context = new SessionContextVO();
        when(sessionJournalService.project("turn-1")).thenReturn(context);

        assertThat(controller.project("turn-1").getData()).isSameAs(context);
    }

    @Test
    void endpointsAreReadOnlyAndRequireTracePermissionUnderApiPrefix() {
        RequirePermission permission = SessionEventController.class.getAnnotation(RequirePermission.class);
        assertThat(permission.value()).containsExactly("agent:trace");

        // 路径必须在 /api 前缀下：网关路由、前端代理、登录上下文拦截器都只覆盖 /api/**
        RequestMapping mapping = SessionEventController.class.getAnnotation(RequestMapping.class);
        assertThat(mapping.value()).containsExactly("/api/v1/agents/session-events");
        // 方法级约束（@NotBlank / @Size）靠类上的 @Validated 才会生效
        assertThat(SessionEventController.class.getAnnotation(Validated.class)).isNotNull();
    }

    @Test
    void identifiersAreRequiredAndBounded() throws Exception {
        Method listRuns = SessionEventController.class.getMethod("listRuns", String.class);
        Method listEvents = SessionEventController.class.getMethod("listEvents", String.class);
        Method project = SessionEventController.class.getMethod("project", String.class);

        for (Method endpoint : List.of(listRuns, listEvents, project)) {
            NotBlank notBlank = endpoint.getParameters()[0].getAnnotation(NotBlank.class);
            Size size = endpoint.getParameters()[0].getAnnotation(Size.class);
            assertThat(notBlank).as(endpoint.getName() + " 的 ID 必填").isNotNull();
            assertThat(size).as(endpoint.getName() + " 的 ID 有长度上限").isNotNull();
            assertThat(size.max()).isEqualTo(64);
        }
    }
}
