package com.szjx.personnel.server.auth;

import com.szjx.personnel.server.service.LogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

/** 审计拦截器:导出路由覆盖、操作结果标记、来源IP仅信任配置代理 */
class OpLogInterceptorAuditTest {
    private LogService logs;
    private OpLogInterceptor interceptor;
    private OpLogInterceptor withProxy;

    @BeforeEach
    void setUp() {
        logs = mock(LogService.class);
        interceptor = new OpLogInterceptor(logs, mock(JdbcTemplate.class));
        withProxy = new OpLogInterceptor(logs, mock(JdbcTemplate.class), "10.1.1.9, 127.0.0.1");
    }

    private MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setAttribute("authUser", "admin");
        return request;
    }

    @Test
    void recordsRollcallAndRosterExcelExports() {
        interceptor.afterCompletion(request("GET", "/api/personnel/rollcall/excel"),
                new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "导出点名册", "Excel导出", "127.0.0.1");
        interceptor.afterCompletion(request("GET", "/api/personnel/roster/excel"),
                new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "导出花名册", "Excel导出", "127.0.0.1");
    }

    @Test
    void recordsModuleExportByPath() {
        interceptor.afterCompletion(request("GET", "/api/fitness/export"),
                new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "导出体能考核", "Excel导出", "127.0.0.1");
    }

    @Test
    void marksFailedWriteWithHttpStatus() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(500);
        interceptor.afterCompletion(request("POST", "/api/personnel"), response, null, null);
        verify(logs).record("admin", "新增人员管理(未成功)", "HTTP 500", "127.0.0.1");
    }

    @Test
    void successWriteHasNoFailureMark() {
        interceptor.afterCompletion(request("POST", "/api/personnel"),
                new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增人员管理", "", "127.0.0.1");
    }

    @Test
    void rejectedExportAlsoMarked() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(403);
        interceptor.afterCompletion(request("GET", "/api/personnel/rollcall/excel"), response, null, null);
        verify(logs).record(eq("admin"), eq("导出点名册(未成功)"), startsWith("HTTP 403"), eq("127.0.0.1"));
    }

    @Test
    void clientIpIgnoresForwardedHeaderWithoutTrustedProxy() {
        MockHttpServletRequest request = request("GET", "/api/personnel/rollcall/excel");
        request.addHeader("X-Forwarded-For", "6.6.6.6");
        assertEquals("127.0.0.1", interceptor.clientIp(request),
                "未配置可信代理:即使带 X-Forwarded-For 也必须用直连地址,防伪造");
    }

    @Test
    void clientIpTrustsForwardedHeaderOnlyFromConfiguredProxy() {
        MockHttpServletRequest request = request("GET", "/api/personnel/rollcall/excel");
        request.addHeader("X-Forwarded-For", "6.6.6.6, 10.1.1.9");
        assertEquals("6.6.6.6", withProxy.clientIp(request),
                "直连方127.0.0.1在信任列表内:取XFF首项");
    }

    @Test
    void clientIpFallsBackToRemoteWhenForwardedBlankOrUnknown() {
        MockHttpServletRequest unknown = request("GET", "/api/fitness/export");
        unknown.addHeader("X-Forwarded-For", "unknown");
        assertEquals("127.0.0.1", withProxy.clientIp(unknown));
        MockHttpServletRequest empty = request("GET", "/api/fitness/export");
        empty.addHeader("X-Forwarded-For", "  ");
        assertEquals("127.0.0.1", withProxy.clientIp(empty));
    }

    @Test
    void clientIpHandlesCommaChainFromTrustedHop() {
        MockHttpServletRequest request = request("GET", "/api/fitness/export");
        request.setRemoteAddr("10.1.1.9");
        request.addHeader("X-Forwarded-For", "6.6.6.6, 10.1.1.9");
        assertEquals("6.6.6.6", withProxy.clientIp(request));
    }

    @Test
    void queryWithoutExportOrWriteIsNotLogged() {
        interceptor.afterCompletion(request("GET", "/api/personnel"),
                new MockHttpServletResponse(), null, null);
        verifyNoInteractions(logs);
    }

    /** 此前缺失中文名的模块:日志必须是小白能看懂的中文,而不是"新增organization"这类组合 */
    @Test
    void previouslyEnglishModulesLogInChinese() {
        interceptor.afterCompletion(request("POST", "/api/organization"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增组织", "", "127.0.0.1");
        interceptor.afterCompletion(request("POST", "/api/absence"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增在外登记", "", "127.0.0.1");
        interceptor.afterCompletion(request("POST", "/api/message"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增站内信", "", "127.0.0.1");
        interceptor.afterCompletion(request("PUT", "/api/fitness-matrix"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "修改体能标准", "", "127.0.0.1");
        interceptor.afterCompletion(request("POST", "/api/phone"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增手机设备", "", "127.0.0.1");
    }

    /** 组织建设子资源:成员/排序/名册按子资源语义命名,详情带人名或组织名 */
    @Test
    void organizationSubResourcesUseFriendlyNames() {
        MockHttpServletRequest addMember = request("POST", "/api/organization/5/members");
        addMember.setAttribute("opLogName", "一连");
        interceptor.afterCompletion(addMember, new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "新增组织成员", "一连(ID 5)", "127.0.0.1");

        MockHttpServletRequest editMember = request("PUT", "/api/organization/5/members/12");
        editMember.setAttribute("opLogName", "张三");
        interceptor.afterCompletion(editMember, new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "修改组织成员", "张三(ID 12)", "127.0.0.1");

        MockHttpServletRequest reorder = request("PUT", "/api/organization/5/members/reorder");
        reorder.setAttribute("opLogName", "一连");
        interceptor.afterCompletion(reorder, new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "调整组织成员排序", "一连(ID 5)", "127.0.0.1");

        interceptor.afterCompletion(request("GET", "/api/organization/5/roster/excel"),
                new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "导出组织名册", "Excel导出", "127.0.0.1");
    }

    /** 动词性子路径(延期/归队/审批/已读/接收上报)用专门的人话动作名 */
    @Test
    void verbSubPathsUsePlainActionNames() {
        MockHttpServletRequest postpone = request("POST", "/api/absence/7/postpone");
        postpone.setAttribute("opLogName", "张三(2026-01-01离开)");
        interceptor.afterCompletion(postpone, new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "延期在外登记", "张三(2026-01-01离开)(ID 7)", "127.0.0.1");

        interceptor.afterCompletion(request("PUT", "/api/approval/3/approve"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "审批通过", "ID 3", "127.0.0.1");

        interceptor.afterCompletion(request("POST", "/api/message/read-all"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "全部标为已读", "", "127.0.0.1");

        interceptor.afterCompletion(request("POST", "/api/report/import"), new MockHttpServletResponse(), null, null);
        verify(logs).record("admin", "接收下级上报数据", "", "127.0.0.1");
    }

    /** 成员改名预取走 organization_member 表(成员 ID),不能错取组织名 */
    @Test
    void memberPutPrefetchesMemberNameNotOrgName() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OpLogInterceptor it = new OpLogInterceptor(logs, jdbc);
        when(jdbc.queryForList(startsWith("SELECT (SELECT name FROM personnel"), eq(12L)))
                .thenReturn(java.util.Collections.singletonList(java.util.Collections.singletonMap("name", "张三")));
        MockHttpServletRequest req = request("PUT", "/api/organization/5/members/12");
        it.preHandle(req, new MockHttpServletResponse(), null);
        verify(jdbc).queryForList(contains("organization_member"), eq(12L));
        assertEquals("张三", req.getAttribute("opLogName"));
    }
}
