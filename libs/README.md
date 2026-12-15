# libs

## ysm-3.0-dev-compileonly.jar

- **用途**：本模组编译期需要的 YSM 3.0 类型，只在 `compileOnly` 里使用，不会打进 `ysm_relay-*.jar`。
- **来源**：从 YSM 主仓的 `build/classes/java/main` 打包而成，供「克隆即可构建」使用。
- **许可证**：YSM（Yes Steve Model）以 **Apache License 2.0** 发布；本文件是其编译产物的再分发，遵循同一许可证。
- **更新方式**：如果 YSM 升级了 API，先删除仓库里这份 jar，再设置 `YSM_PROJECT_DIR` 指向新编译的 YSM，运行 `./gradlew ysmDevJar` 重新生成，并提交更新后的 jar。jar 已存在时该任务会跳过。

运行时由玩家实际安装的 YSM 模组提供这些类，请勿把本 jar 放进 `mods/`。

## ysm-3.0-modelid-compileonly.jar

该文件来自关联的 YesSteveModel 源码快照，基线提交为 `81509d78`。只供 `src/current/java` 编译使用，包含 YSM 的主类和声明类型，以及该仓库的 LICENSE 和 NOTICE.md。没有打入运行模组。两套 3.0-dev 依赖的同名方法有不同签名，不能互换。

在新版 YSM 项目中编译后，可用下列命令重建依赖并将产物放回 relay 的 `libs/`。

```sh
./gradlew compileJava
jar --create --file ysm-3.0-modelid-compileonly.jar -C build/classes/java/main com/elfmcys/ysm -C build/classes/java/declaration com/elfmcys/ysm/api LICENSE NOTICE.md
```

## quickbuf-runtime-1.4.1-ysm.jar

从关联 YSM 工程的 `libs/` 复制，SHA-256 为 `A4521DEB8BB246E7B23A9E384233D4E3B92CA586BC64E6EB3760DB9FF5128838`。该文件只供 Java 编译器解析 YSM 模型数据类型的基类。运行时由 YSM 提供解析器，relay 不内嵌这份依赖，玩家无需安装。随附上游提供的 [QuickBuffers 许可证](quickbuffers-LICENSE.txt)。
