package com.wcow.platform.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import java.util.List;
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
    // 3. auth 仅允许依赖 user.api
    ArchRule authRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.auth..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.auth..", "com.wcow.platform.feature.user.api.."));
    // 4. team 仅允许依赖 project.api
    ArchRule teamRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.team..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.team..", "com.wcow.platform.feature.project.api.."));
    // 5. project 仅允许依赖 team.api
    ArchRule projectRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.project..")
            .should()
            .dependOnClassesThat(
                featurePackagesOutside(
                    "com.wcow.platform.feature.project..", "com.wcow.platform.feature.team.api.."));
    // 6. user 与 health 不依赖任何其他 feature
    ArchRule userRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.feature.user..")
            .should()
            .dependOnClassesThat(featurePackagesOutside("com.wcow.platform.feature.user.."));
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
