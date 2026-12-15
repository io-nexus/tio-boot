package nexus.io.tio.boot;

import nexus.io.context.BootConfiguration;
import nexus.io.context.Context;
import nexus.io.tio.boot.context.TioApplicationContext;
import nexus.io.tio.boot.module.GenericModule;
import nexus.io.tio.boot.module.ModuleConfiguration;

/**
 * @author Ping E Lee
 */
public class TioApplication {

  public static Context run(Class<?> primarySource, String[] args) {
    return run(new Class<?>[] { primarySource }, args);
  }

  /** Start one service without component scanning, using the module's default name and port. */
  public static Context run(ModuleConfiguration configuration, GenericModule module, String[] args) {
    return run(null, configuration, module, args);
  }

  /** Start one service with an explicit source for annotation scanning. */
  public static Context run(Class<?> primarySource, ModuleConfiguration configuration, GenericModule module, String[] args) {
    return new TioApplicationContext().runModules(primarySource, configuration, new GenericModule[] { module }, true, args);
  }

  /** Start one server for all modules without component scanning, using the application's name and port. */
  public static Context run(ModuleConfiguration configuration, GenericModule[] modules, String[] args) {
    return run(null, configuration, modules, args);
  }

  /** Start one server for all modules with an explicit source for annotation scanning. */
  public static Context run(Class<?> primarySource, ModuleConfiguration configuration, GenericModule[] modules, String[] args) {
    return new TioApplicationContext().runModules(primarySource, configuration, modules, false, args);
  }

  public static Context run(Class<?>[] primarySources, String[] args) {
    Context context = new TioApplicationContext();
    return context.run(primarySources, args);
  }

  public static Context run(Class<?> primarySource, BootConfiguration tioBootConfiguration, String[] args) {
    return run(new Class<?>[] { primarySource }, tioBootConfiguration, args);
  }

  public static Context run(Class<?>[] primarySources, BootConfiguration tioBootConfiguration, String[] args) {
    Context context = new TioApplicationContext();
    return context.run(primarySources, tioBootConfiguration, args);
  }

  public static Context run(BootConfiguration tioBootConfiguration, String[] args) {
    Context context = new TioApplicationContext();
    return context.run(tioBootConfiguration, args);
  }

  public static Context run(BootConfiguration bootConfiguration) {
    Context context = new TioApplicationContext();
    return context.run(bootConfiguration);
  }
}