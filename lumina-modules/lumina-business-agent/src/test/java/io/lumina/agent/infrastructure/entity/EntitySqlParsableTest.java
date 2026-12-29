package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 每个实体的列清单都要能被 JSqlParser 解析
 *
 * <p>{@code TenantLineInnerInterceptor} 在每条 SQL 前面先解析一遍再追加租户条件（忽略租户的表也要解析）。
 * 列名撞上 JSqlParser 的保留字（如 {@code OUTPUT}）时，这张表的 SELECT / INSERT / UPDATE 在真实进程里全部失败，
 * 而 mock 了 Mapper 的单测一条真实 SQL 都不跑——工作流实例 / 节点日志曾经就这样坏了很久没人发现（V76）。
 * 这里把 MyBatis-Plus 为每个实体生成的 SELECT 列清单与 UPDATE 的 SET 子句原样交给 JSqlParser。
 */
class EntitySqlParsableTest {

    @Test
    void everyEntityColumnListParses() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(TableName.class));

        List<String> failures = new ArrayList<>();
        int entities = 0;
        for (BeanDefinition definition : scanner.findCandidateComponents("io.lumina")) {
            Class<?> entity = Class.forName(definition.getBeanClassName());
            TableInfo tableInfo = TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
            entities++;

            String select = "SELECT " + tableInfo.getAllSqlSelect() + " FROM " + tableInfo.getTableName();
            String update = "UPDATE " + tableInfo.getTableName() + " SET " + tableInfo.getFieldList().stream()
                    .map(TableFieldInfo::getColumn)
                    .map(column -> column + " = ?")
                    .collect(Collectors.joining(", "));
            for (String sql : List.of(select, update)) {
                try {
                    CCJSqlParserUtil.parse(sql);
                } catch (Exception e) {
                    failures.add(entity.getSimpleName() + " -> " + e.getMessage().split("\n")[0]
                            + " | " + sql.substring(0, Math.min(sql.length(), 160)));
                }
            }
        }

        // 扫描本身失效（包名改了、扫描器被过滤掉）时不能静默通过
        assertThat(entities).isGreaterThan(40);
        assertThat(failures)
                .withFailMessage("这些实体的列名 JSqlParser 解析不了，租户拦截器会让它们在真实进程里读写失败：%n%s",
                        String.join("%n", failures))
                .isEmpty();
    }
}
