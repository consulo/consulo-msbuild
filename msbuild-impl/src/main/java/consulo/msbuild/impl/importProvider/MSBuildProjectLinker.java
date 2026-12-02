package consulo.msbuild.impl.importProvider;

import consulo.application.Application;
import consulo.application.WriteAction;
import consulo.application.util.concurrent.AppExecutorUtil;
import consulo.annotation.access.RequiredReadAction;
import consulo.module.ModifiableModuleModel;
import consulo.module.Module;
import consulo.module.ModuleManager;
import consulo.module.content.ModuleRootManager;
import consulo.module.content.layer.ModifiableRootModel;
import consulo.msbuild.impl.autoimport.MSBuildProjectAware;
import consulo.msbuild.daemon.impl.MSBuildDaemonService;
import consulo.msbuild.MSBuildProcessProvider;
import consulo.msbuild.module.extension.MSBuildSolutionMutableModuleExtension;
import consulo.project.Project;
import consulo.msbuild.localize.MSBuildLocalize;
import consulo.ui.InputBoxBuilder;
import consulo.virtualFileSystem.LocalFileSystem;
import consulo.virtualFileSystem.VirtualFile;
import jakarta.annotation.Nonnull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

/**
 * Links a solution or a project file to an opened project the way the import does when nobody changes its step: the
 * bundle there is - the user picks one when there are several - a root module over the directory of the file, then the tracker of the builds reloads it, so the
 * daemon reads what is in it.
 *
 * @author VISTALL
 * @since 2026-12-02
 */
public final class MSBuildProjectLinker {
    private MSBuildProjectLinker() {
    }

    /**
     * @param filePath    the solution or the project file
     * @param fileSetter  sets the file on the extension of the root module
     */
    public static CompletableFuture<?> link(@Nonnull Project project,
                                     @Nonnull String filePath,
                                     @Nonnull BiConsumer<MSBuildSolutionMutableModuleExtension<?>, VirtualFile> fileSetter) {
        Application application = project.getApplication();
        return CompletableFuture.supplyAsync(() -> {
                VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByPath(filePath);
                if (file == null) {
                    throw new IllegalArgumentException("No " + filePath);
                }
                return file;
            }, AppExecutorUtil.getAppExecutorService())
            .thenCompose(file -> chooseBundle(project, application, file).thenApplyAsync(bundle -> {
                createRootModule(project, file, bundle, fileSetter);
                return file;
            }, AppExecutorUtil.getAppExecutorService()))
            .<Object>thenCompose(file -> {
                // the first read of the solution goes through the tracker, which then knows the project is up to date
                MSBuildProjectAware aware = MSBuildProjectAware.register(project);
                if (aware == null) {
                    return MSBuildDaemonService.getInstance(project).forceUpdate().toCompletableFuture().thenApply(context -> context);
                }
                return aware.reload().thenApply(result -> result);
            });
    }

    private record Bundle(String name, MSBuildProcessProvider provider) {
    }

    /**
     * The bundle there is, or the one the user picks when there are several.
     */
    private static CompletableFuture<Bundle> chooseBundle(Project project, Application application, VirtualFile file) {
        List<Bundle> bundles = new ArrayList<>();
        for (MSBuildProcessProvider provider : application.getExtensionList(MSBuildProcessProvider.class)) {
            provider.fillBundles(sdk -> bundles.add(new Bundle(sdk.getName(), provider)));
        }
        if (bundles.isEmpty()) {
            return CompletableFuture.failedFuture(
                new IllegalStateException("No MSBuild bundle to import " + file.getName() + " with: add the SDK of .NET, Mono or .NET Framework")
            );
        }
        if (bundles.size() == 1) {
            return CompletableFuture.completedFuture(bundles.get(0));
        }

        List<String> names = new ArrayList<>(bundles.size());
        for (Bundle bundle : bundles) {
            names.add(bundle.name());
        }
        return CompletableFuture.supplyAsync(() -> InputBoxBuilder.items(names)
                .asQuestion()
                .title(MSBuildLocalize.linkBundleChooseTitle())
                .text(MSBuildLocalize.linkBundleChooseText(file.getName()))
                .value(names.get(names.size() - 1))
                .showAsync(), project.getUIAccess())
            .thenCompose(future -> future)
            .thenApply(name -> bundles.get(names.indexOf(name)));
    }

    private static void createRootModule(Project project,
                                         VirtualFile file,
                                         Bundle bundle,
                                         BiConsumer<MSBuildSolutionMutableModuleExtension<?>, VirtualFile> fileSetter) {
        WriteAction.runAndWait(() -> {
            ModifiableModuleModel moduleModel = ModuleManager.getInstance(project).getModifiableModel();
            VirtualFile directory = file.getParent();
            ModifiableRootModel rootModel = createModuleWithSingleContent(directory.getName(), directory, moduleModel);

            MSBuildSolutionMutableModuleExtension<?> extension =
                rootModel.getExtensionWithoutCheck(bundle.provider().getSolutionModuleExtensionId());
            if (extension == null) {
                rootModel.dispose();
                moduleModel.dispose();
                throw new IllegalStateException("No module extension " + bundle.provider().getSolutionModuleExtensionId());
            }
            extension.setEnabled(true);
            fileSetter.accept(extension, file);
            extension.setSdkName(bundle.name());
            extension.setProcessProviderId(bundle.provider().getId());

            rootModel.commit();
            moduleModel.commit();
        });
    }

    @RequiredReadAction
    private static ModifiableRootModel createModuleWithSingleContent(String dirName, VirtualFile dir, ModifiableModuleModel modifiableModuleModel) {
        Module module = modifiableModuleModel.newModule(dirName + " (Root)", dir.getPath());

        ModifiableRootModel modifiableModel = ModuleRootManager.getInstance(module).getModifiableModel();
        modifiableModel.addContentEntry(dir);
        return modifiableModel;
    }
}
