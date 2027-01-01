package com.wcow.platform.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/**
 * 模块依赖方向架构测试。
 *
 * <p>使用 ArchUnit 校验 com.wcow.platform 下生产代码的依赖方向：common/config 不依赖 feature 与 gateway，feature
 * 模块之间仅允许依赖对方 api 包，gateway/web/logging 不依赖 feature 与 config，feature api 接口均存在实现类，feature 包不直接调用
 * {@code Mono.fromCallable} 与 {@code Mono.fromRunnable}。
 */
class ArchitectureTest {

  /** MyBatis-Plus 字符串列名条件构造器全限定名。 */
  private static final String QUERY_WRAPPER =
      "com.baomidou.mybatisplus.core.conditions.query.QueryWrapper";

  /** MyBatis-Plus 字符串列名更新构造器全限定名。 */
  private static final String UPDATE_WRAPPER =
      "com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper";

  /** MyBatis-Plus 构造器工厂全限定名。 */
  private static final String WRAPPERS = "com.baomidou.mybatisplus.core.toolkit.Wrappers";

  /** MyBatis-Plus 条件构造器基类全限定名。 */
  private static final String ABSTRACT_WRAPPER =
      "com.baomidou.mybatisplus.core.conditions.AbstractWrapper";

  /** 禁止调用的字符串 SQL 片段方法名集合。 */
  private static final Set<String> STRING_SQL_WRAPPER_METHODS =
      Set.of("inSql", "notInSql", "apply", "last", "exists", "notExists", "having");

  /** 禁止调用的字符串列名构造器工厂方法名集合。 */
  private static final Set<String> STRING_WRAPPER_FACTORY_METHODS = Set.of("query", "update");

  /** Redis 客户端类型全限定名集合，生产代码仅 RedisUtil 允许依赖。 */
  private static final Set<String> REDIS_CLIENT_TYPES =
      Set.of(
          "org.springframework.data.redis.core.StringRedisTemplate",
          "org.springframework.data.redis.core.RedisTemplate",
          "org.springframework.data.redis.core.RedisOperations",
          "org.springframework.data.redis.core.ReactiveRedisTemplate",
          "org.springframework.data.redis.core.ReactiveRedisOperations");

  /** 唯一允许依赖 Redis 客户端的生产类全限定名。 */
  private static final String REDIS_UTIL_CLASS = "com.wcow.platform.common.util.RedisUtil";

  /** Jackson 统一配置所在包名。 */
  private static final String SERIALIZATION_PACKAGE = "com.wcow.platform.common.serialization";

  /** JWT 专用 JSON 配置类全限定名，保持令牌声明数值格式。 */
  private static final String JWT_UTIL_CLASS = "com.wcow.platform.feature.auth.JwtUtil";

  /** Jackson ObjectMapper 全限定名。 */
  private static final String OBJECT_MAPPER = "tools.jackson.databind.ObjectMapper";

  /** 校验各模块包之间的依赖方向符合约定。 */
  @Test
  void moduleDependenciesFollowAllowedDirections() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    // 确保实际导入到待校验类，避免空集合导致规则空跑
    Assertions.assertFalse(classes.isEmpty());

    // 1. common 不依赖 feature 与 gateway
    ArchRule commonRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.common..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.wcow.platform.feature..", "com.wcow.platform.gateway..");
    // 2. config 不依赖 feature 与 gateway
    ArchRule configRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.config..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.wcow.platform.feature..", "com.wcow.platform.gateway..");
    // 3. auth 仅允许依赖 user.api、email.api、audit.api
    ArchRule authRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.auth..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.auth..",
                    "com.wcow.platform.feature.user.api..",
                    "com.wcow.platform.feature.email.api..",
                    "com.wcow.platform.feature.audit.api.."));
    // 4. team 仅允许依赖 project.api、user.api
    ArchRule teamRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.team..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.team..",
                    "com.wcow.platform.feature.project.api..",
                    "com.wcow.platform.feature.user.api.."));
    // 5. project 仅允许依赖 team.api
    ArchRule projectRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.project..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.project..", "com.wcow.platform.feature.team.api.."));
    // 6. user 仅允许依赖 email.api、audit.api；email 与 audit 不依赖任何其他 feature
    ArchRule userRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.user..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.user..",
                    "com.wcow.platform.feature.email.api..",
                    "com.wcow.platform.feature.audit.api.."));
    ArchRule emailRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.email..")
            .should()
            .dependOnClassesThat(featurePackagesOutside("com.wcow.platform.feature.email.."));
    ArchRule auditRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.audit..")
            .should()
            .dependOnClassesThat(featurePackagesOutside("com.wcow.platform.feature.audit.."));
    ArchRule healthRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.health..")
            .should()
            .dependOnClassesThat(featurePackagesOutside("com.wcow.platform.feature.health.."));
    // 7. gateway 不依赖 feature 与 config
    ArchRule gatewayRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.gateway..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.wcow.platform.feature..", "com.wcow.platform.config..");
    // web 与 logging 不依赖 feature、gateway 与 config
    ArchRule webAndLoggingRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAnyPackage("com.wcow.platform.web..", "com.wcow.platform.logging..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "com.wcow.platform.feature..",
                "com.wcow.platform.gateway..",
                "com.wcow.platform.config..");

    commonRule.check(classes);
    configRule.check(classes);
    authRule.check(classes);
    teamRule.check(classes);
    projectRule.check(classes);
    userRule.check(classes);
    emailRule.check(classes);
    auditRule.check(classes);
    healthRule.check(classes);
    gatewayRule.check(classes);
    webAndLoggingRule.check(classes);
  }

  /** 校验 feature 包不直接调用 Mono.fromCallable 与 Mono.fromRunnable，阻塞调用统一经 RespUtil 包装。 */
  @Test
  void featureControllersUseRespUtilForBlockingCalls() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    Assertions.assertFalse(classes.isEmpty());

    // 11. feature 包禁止直接调用 Mono.fromCallable 与 Mono.fromRunnable，必须经 common.util.RespUtil 包装
    ArchRule featureCallableRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature..")
            .should()
            .callMethod(Mono.class, "fromCallable", Callable.class);
    ArchRule featureRunnableRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature..")
            .should()
            .callMethod(Mono.class, "fromRunnable", Runnable.class);

    featureCallableRule.check(classes);
    featureRunnableRule.check(classes);
  }

  /** 校验 feature 各模块 api 包内接口均存在生产实现类。 */
  @Test
  void apiInterfacesHaveImplementations() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    Assertions.assertFalse(classes.isEmpty());
    List<JavaClass> apiInterfaces =
        classes.stream()
            .filter(JavaClass::isInterface)
            .filter(
                item ->
                    item.getPackageName()
                        .matches("com\\.wcow\\.platform\\.feature\\.[^.]+(\\.api)"))
            .toList();
    Assertions.assertFalse(apiInterfaces.isEmpty());
    for (JavaClass apiInterface : apiInterfaces) {
      boolean implemented =
          classes.stream()
              .filter(item -> !item.isInterface())
              .anyMatch(item -> item.getInterfaces().contains(apiInterface));
      Assertions.assertTrue(implemented, apiInterface.getName() + " 缺少生产实现类");
    }
  }

  /** 校验 SQL 条件构造统一使用 Lambda 且禁止字符串 SQL 片段。 */
  @Test
  void sqlWrappersUseLambdaAndNoStringSql() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    Assertions.assertFalse(classes.isEmpty());

    // 规则 1：禁止生产代码构造 QueryWrapper、UpdateWrapper
    ArchRule noStringWrapperConstructionRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .should()
            .callConstructorWhere(
                DescribedPredicate.<JavaConstructorCall>describe(
                    "constructs QueryWrapper or UpdateWrapper",
                    call ->
                        call.getTargetOwner().isAssignableTo(QUERY_WRAPPER)
                            || call.getTargetOwner().isAssignableTo(UPDATE_WRAPPER)));
    // 规则 2：禁止生产代码调用 Wrappers#query、Wrappers#update
    ArchRule noStringWrapperFactoryRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .should()
            .callMethodWhere(
                DescribedPredicate.<JavaMethodCall>describe(
                    "calls Wrappers.query or Wrappers.update",
                    call ->
                        call.getTargetOwner().isAssignableTo(WRAPPERS)
                            && STRING_WRAPPER_FACTORY_METHODS.contains(call.getName())));
    // 规则 3：禁止生产代码调用字符串 SQL 片段方法
    ArchRule noStringSqlFragmentRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .should()
            .callMethodWhere(stringSqlWrapperCall());

    noStringWrapperConstructionRule.check(classes);
    noStringWrapperFactoryRule.check(classes);
    noStringSqlFragmentRule.check(classes);
  }

  /** 校验 Redis 访问统一经 RedisUtil，JSON 配置仅允许集中在 JsonSerializer 与 JwtUtil。 */
  @Test
  void redisAndJsonConfigurationAreRestricted() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    Assertions.assertFalse(classes.isEmpty());

    // 12. 除 common.util.RedisUtil 外，生产包禁止依赖 Redis 客户端（含 Reactive 模板）
    DescribedPredicate<JavaClass> redisClientAllowedSource =
        DescribedPredicate.describe(
            "are RedisUtil", javaClass -> REDIS_UTIL_CLASS.equals(javaClass.getName()));
    ArchRule redisClientRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .and(DescribedPredicate.not(redisClientAllowedSource))
            .should()
            .dependOnClassesThat(
                DescribedPredicate.describe(
                    "are Redis client types",
                    javaClass -> REDIS_CLIENT_TYPES.contains(javaClass.getName())));

    // 13. JsonMapper.builder()、new JsonMapper(、new ObjectMapper( 仅允许出现在
    // common.serialization 与 JwtUtil
    DescribedPredicate<JavaClass> jacksonConfigAllowedSource =
        DescribedPredicate.describe(
            "are allowed to configure Jackson",
            javaClass ->
                SERIALIZATION_PACKAGE.equals(javaClass.getPackageName())
                    || javaClass.getPackageName().startsWith(SERIALIZATION_PACKAGE + ".")
                    || JWT_UTIL_CLASS.equals(javaClass.getName()));
    ArchRule jsonMapperBuilderRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .and(DescribedPredicate.not(jacksonConfigAllowedSource))
            .should()
            .callMethodWhere(
                DescribedPredicate.<JavaMethodCall>describe(
                    "calls JsonMapper.builder()",
                    call ->
                        call.getTargetOwner().isAssignableTo(OBJECT_MAPPER)
                            && "builder".equals(call.getName())));
    ArchRule jsonMapperConstructorRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform..")
            .and(DescribedPredicate.not(jacksonConfigAllowedSource))
            .should()
            .callConstructorWhere(
                DescribedPredicate.<JavaConstructorCall>describe(
                    "constructs JsonMapper or ObjectMapper",
                    call -> call.getTargetOwner().isAssignableTo(OBJECT_MAPPER)));

    redisClientRule.check(classes);
    jsonMapperBuilderRule.check(classes);
    jsonMapperConstructorRule.check(classes);
  }

  /**
   * 构造“调用 MyBatis-Plus 条件构造器字符串 SQL 片段方法”的判定谓词。
   *
   * @return 方法调用谓词
   */
  private static DescribedPredicate<JavaMethodCall> stringSqlWrapperCall() {
    return DescribedPredicate.describe(
        "calls string SQL fragment method of MyBatis-Plus wrapper",
        call ->
            call.getTargetOwner().isAssignableTo(ABSTRACT_WRAPPER)
                && STRING_SQL_WRAPPER_METHODS.contains(call.getName()));
  }

  /**
   * 构造“位于 feature 包且不属于允许包”的依赖判定谓词。
   *
   * @param allowedPackages 允许依赖的包模式
   * @return 依赖类谓词
   */
  private static DescribedPredicate<JavaClass> featurePackagesOutside(String... allowedPackages) {
    return JavaClass.Predicates.resideInAPackage("com.wcow.platform.feature..")
        .and(JavaClass.Predicates.resideOutsideOfPackages(allowedPackages));
  }
}
