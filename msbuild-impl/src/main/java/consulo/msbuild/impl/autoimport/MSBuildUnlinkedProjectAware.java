package consulo.msbuild.impl.autoimport;

import consulo.annotation.component.ExtensionImpl;
import consulo.application.Application;
import consulo.application.WriteAction;
import consulo.disposer.Disposable;
import consulo.disposer.Disposer;
import consulo.externalSystem.autolink.ExternalSystemProjectLinkListener;
import consulo.externalSystem.autolink.ExternalSystemUnlinkedProjectAware;
import consulo.externalSystem.model.ProjectSystemId;
import consulo.module.ModuleManager;
import consulo.msbuild.MSBuildProjectFile;
import consulo.msbuild.impl.importProvider.MSBuildProjectLinker;
import consulo.msbuild.module.extension.MSBuildSolutionModuleExtension;
import consulo.project.Project;
import consulo.util.dataholder.Key;
import consulo.util.io.FileUtil;
import consulo.virtualFileSystem.VirtualFile;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * A solution, or a project file where there is no solution, which no module follows yet.
 *
 * @author VISTALL
 * @since 2026-12-02
 */
@ExtensionImpl
public class MSBuildUnlinkedProjectAware implements ExternalSystemUnlinkedProjectAware {
    private static final Set<String> SOLUTION_EXTENSIONS = Set.of("sln", "slnx");

    private static final Key<List<ExternalSystemProjectLinkListener>> LISTENERS = Key.create("MSBuildUnlinkedProjectAware.listeners");

    private final Application myApplication;

    @Inject
    public MSBuildUnlinkedProjectAware(Application application) {
        myApplication = application;
    }

    @Nonnull
    @Override
    public ProjectSystemId getSystemId() {
        return MSBuildProjectAware.SYSTEM_ID;
    }

    @Nonnull
    @Override
    public String[] buildFileExtensions() {
        return SOLUTION_EXTENSIONS.toArray(String[]::new);
    }

    @Override
    public boolean isBuildFile(@Nonnull Project project, @Nonnull VirtualFile buildFile) {
        if (buildFile.isDirectory()) {
            return false;
        }
        String extension = buildFile.getExtension();
        if (extension == null) {
            return false;
        }
        if (SOLUTION_EXTENSIONS.contains(extension)) {
            return true;
        }
        // a project file stands for the build only where there is no solution
        VirtualFile directory = buildFile.getParent();
        return MSBuildProjectFile.listAll(myApplication).contains(extension) && directory != null && findSolution(directory.toNioPath()) == null;
    }

    @Override
    public boolean isLinkedProject(@Nonnull Project project, @Nonnull String externalProjectPath) {
        MSBuildSolutionModuleExtension<?> extension = MSBuildSolutionModuleExtension.getSolutionModuleExtension(project);
        if (extension == null) {
            return false;
        }
        VirtualFile file = extension.getSolutionFile() != null ? extension.getSolutionFile() : extension.getProjectFile();
        VirtualFile directory = file == null ? null : file.getParent();
        return directory != null && FileUtil.pathsEqual(directory.getPath(), externalProjectPath);
    }

    @Override
    public void subscribe(@Nonnull Project project, @Nonnull ExternalSystemProjectLinkListener listener, @Nonnull Disposable parentDisposable) {
        List<ExternalSystemProjectLinkListener> listeners = project.putUserDataIfAbsent(LISTENERS, new CopyOnWriteArrayList<>());
        listeners.add(listener);
        Disposer.register(parentDisposable, () -> listeners.remove(listener));
    }

    @Nonnull
    @Override
    public CompletableFuture<?> linkAndLoadProjectAsync(@Nonnull Project project, @Nonnull String externalProjectPath) {
        Path directory = Path.of(externalProjectPath);
        Path solution = findSolution(directory);
        CompletableFuture<?> linked;
        if (solution != null) {
            linked = MSBuildProjectLinker.link(project, solution.toString(), (extension, file) -> extension.setSolutionFileUrl(file.getUrl()));
        }
        else {
            Path projectFile = findProjectFile(directory);
            if (projectFile == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("No solution or project file in " + externalProjectPath));
            }
            linked = MSBuildProjectLinker.link(project, projectFile.toString(), (extension, file) -> extension.setProjectFileUrl(file.getUrl()));
        }
        return linked.thenRun(() -> {
            List<ExternalSystemProjectLinkListener> listeners = project.getUserData(LISTENERS);
            if (listeners != null) {
                listeners.forEach(listener -> listener.onProjectLinked(externalProjectPath));
            }
        });
    }

    @Nonnull
    @Override
    public CompletableFuture<?> unlinkProject(@Nonnull Project project, @Nonnull String externalProjectPath) {
        MSBuildSolutionModuleExtension<?> extension = MSBuildSolutionModuleExtension.getSolutionModuleExtension(project);
        if (extension != null && isLinkedProject(project, externalProjectPath)) {
            WriteAction.runAndWait(() -> ModuleManager.getInstance(project).disposeModule(extension.getModule()));
            List<ExternalSystemProjectLinkListener> listeners = project.getUserData(LISTENERS);
            if (listeners != null) {
                listeners.forEach(listener -> listener.onProjectUnlinked(externalProjectPath));
            }
        }
        return CompletableFuture.completedFuture(null);
    }

    /**
     * @return the solution of the directory, the one named after it when there are several
     */
    @Nullable
    private static Path findSolution(Path directory) {
        List<Path> solutions = listFiles(directory, SOLUTION_EXTENSIONS);
        return pick(directory, solutions);
    }

    @Nullable
    private Path findProjectFile(Path directory) {
        return pick(directory, listFiles(directory, MSBuildProjectFile.listAll(myApplication)));
    }

    @Nullable
    private static Path pick(Path directory, List<Path> files) {
        if (files.isEmpty()) {
            return null;
        }
        String directoryName = directory.getFileName() == null ? "" : directory.getFileName().toString();
        for (Path file : files) {
            if (FileUtil.getNameWithoutExtension(file.getFileName().toString()).equals(directoryName)) {
                return file;
            }
        }
        return files.get(0);
    }

    private static List<Path> listFiles(Path directory, Set<String> extensions) {
        try (Stream<Path> children = Files.list(directory)) {
            return children.filter(Files::isRegularFile)
                .filter(file -> extensions.contains(FileUtil.getExtension(file.getFileName().toString())))
                .sorted()
                .toList();
        }
        catch (IOException e) {
            return List.of();
        }
    }
}
