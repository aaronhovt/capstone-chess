@echo off
setlocal enabledelayedexpansion

rem Compiles the engine and packages the runnable jars. Run "build" for every target or
rem "build <target>" for one of uci, gui, perft, tactical, book, match,
rem stats, datagen, rescore, spsa, docs, package, package-gui, compare, all, or clean.

set "ROOT=%~dp0"
cd /d "%ROOT%"

set "RELEASE=25"
set "OUT=out"
set "JAR_CACHE=jars"
set "WORKTREE=%OUT%\compare-worktree"
set "UCI_JAR=capstone-chess-uci.jar"
set "GUI_JAR=capstone-chess-gui.jar"
set "UCI_MAIN=engine.uci.UciEngine"
set "GUI_MAIN=engine.EngineDriver"
set "MATCH_MAIN=engine.testing.SelfPlayMatch"

rem The network's arithmetic uses this incubator module, which javac and java resolve only when
rem --add-modules names it.
set "VECTOR_MODULE=jdk.incubator.vector"

rem The package target bundles the UCI jar with a Java runtime holding only these modules, and
rem starts it with the vector module added and at most this share of physical memory as heap.
set "PACKAGE_NAME=capstone-chess"
set "PACKAGE_MODULES=java.base,java.management,%VECTOR_MODULE%"
set "PACKAGE_HEAP=-XX:MaxRAMPercentage=75"

rem The package-gui target bundles the GUI jar the same way, with the modules the interface needs
rem and Java's own limit on the heap. Java fails to open a window on a computer set up for a screen
rem reader if jdk.accessibility is missing.
set "PACKAGE_GUI_NAME=Capstone Chess"
set "PACKAGE_GUI_STEM=capstone-chess-gui"
set "PACKAGE_GUI_MODULES=java.base,java.desktop,java.management,java.prefs,jdk.accessibility,%VECTOR_MODULE%"
set "PACKAGE_GUI_ICON=art\capstone-chess.ico"

rem The jar tool writes each archive to a temporary file first. Keeping temporary files under the
rem output directory lets an antivirus exception on the repo cover them. A revision built by
rem "build compare" that lacks these lines inherits them.
set "TMP=%ROOT%%OUT%\tmp"
set "TEMP=%TMP%"
if not exist "%TMP%" mkdir "%TMP%"

set "JDK_BIN="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jar.exe" set "JDK_BIN=%JAVA_HOME%\bin\"
if not defined JDK_BIN (
    for /f "delims=" %%P in ('where javac 2^>nul') do (
        if not defined JDK_BIN if exist "%%~dpPjar.exe" set "JDK_BIN=%%~dpP"
    )
)
if not defined JDK_BIN (
    for /d %%D in ("%ProgramFiles%\Java\jdk-*") do (
        if exist "%%~fD\bin\jar.exe" set "JDK_BIN=%%~fD\bin\"
    )
)
if not defined JDK_BIN (
    echo No JDK was found. Set JAVA_HOME to a JDK %RELEASE% installation and run this again.
    exit /b 1
)
echo Using the JDK at !JDK_BIN!

set "TARGET=%~1"
if not defined TARGET set "TARGET=all"

if /i "%TARGET%"=="all" goto :allTarget
if /i "%TARGET%"=="uci" goto :uciTarget
if /i "%TARGET%"=="gui" goto :guiTarget
if /i "%TARGET%"=="perft" goto :perftTarget
if /i "%TARGET%"=="tactical" goto :tacticalTarget
if /i "%TARGET%"=="book" goto :bookTarget
if /i "%TARGET%"=="match" goto :matchTarget
if /i "%TARGET%"=="stats" goto :statsTarget
if /i "%TARGET%"=="datagen" goto :datagenTarget
if /i "%TARGET%"=="rescore" goto :rescoreTarget
if /i "%TARGET%"=="spsa" goto :spsaTarget
if /i "%TARGET%"=="docs" goto :docsTarget
if /i "%TARGET%"=="package" goto :packageTarget
if /i "%TARGET%"=="package-gui" goto :packageGuiTarget
if /i "%TARGET%"=="compare" goto :compareTarget
if /i "%TARGET%"=="clean" goto :cleanTarget
echo Unknown target: %TARGET%
goto :usage

:allTarget
call :buildUci || exit /b 1
call :buildGui || exit /b 1
call :buildSuite "perft" "engine.testing.PerftSuite" "src\engine\testing\PerftSuite.java" || exit /b 1
call :buildSuite "tactical" "engine.testing.TacticalSuite" "src\engine\testing\TacticalSuite.java" || exit /b 1
call :buildSuite "book" "engine.testing.OpeningBook" "src\engine\testing\OpeningBook.java" || exit /b 1
call :buildSuite "match" "%MATCH_MAIN%" "src\engine\testing\SelfPlayMatch.java" || exit /b 1
call :buildSuite "stats" "engine.testing.SearchStatisticsRun" "src\engine\testing\SearchStatisticsRun.java" || exit /b 1
call :buildSuite "datagen" "engine.testing.TrainingDataRun" "src\engine\testing\TrainingDataRun.java" || exit /b 1
call :buildSuite "rescore" "engine.testing.RescoreRun" "src\engine\testing\RescoreRun.java" || exit /b 1
call :buildSuite "spsa" "engine.testing.SpsaTuner" "src\engine\testing\SpsaTuner.java" || exit /b 1
goto :done

:uciTarget
call :buildUci || exit /b 1
goto :done

:guiTarget
call :buildGui || exit /b 1
goto :done

:perftTarget
call :buildSuite "perft" "engine.testing.PerftSuite" "src\engine\testing\PerftSuite.java" || exit /b 1
goto :done

:tacticalTarget
call :buildSuite "tactical" "engine.testing.TacticalSuite" "src\engine\testing\TacticalSuite.java" || exit /b 1
goto :done

:bookTarget
call :buildSuite "book" "engine.testing.OpeningBook" "src\engine\testing\OpeningBook.java" || exit /b 1
goto :done

:matchTarget
call :buildSuite "match" "%MATCH_MAIN%" "src\engine\testing\SelfPlayMatch.java" || exit /b 1
goto :done

:statsTarget
call :buildSuite "stats" "engine.testing.SearchStatisticsRun" "src\engine\testing\SearchStatisticsRun.java" || exit /b 1
goto :done

:datagenTarget
call :buildSuite "datagen" "engine.testing.TrainingDataRun" "src\engine\testing\TrainingDataRun.java" || exit /b 1
goto :done

:rescoreTarget
call :buildSuite "rescore" "engine.testing.RescoreRun" "src\engine\testing\RescoreRun.java" || exit /b 1
goto :done

:spsaTarget
call :buildSuite "spsa" "engine.testing.SpsaTuner" "src\engine\testing\SpsaTuner.java" || exit /b 1
goto :done

:docsTarget
call :buildDocs || exit /b 1
goto :done

:packageTarget
if not "%~2"=="" goto :packageRevision
call :buildUci || exit /b 1
call :buildPackage "%UCI_JAR%" || exit /b 1
goto :done

:packageRevision
call :buildPackageSource "%~2" uci "%UCI_JAR%" || exit /b 1
call :buildPackage "%OUT%\package-source.jar" || exit /b 1
del /q "%OUT%\package-source.jar"
goto :done

:packageGuiTarget
if not "%~2"=="" goto :packageGuiRevision
call :buildGui || exit /b 1
call :buildGuiPackage "%GUI_JAR%" || exit /b 1
goto :done

:packageGuiRevision
call :buildPackageSource "%~2" gui "%GUI_JAR%" || exit /b 1
call :buildGuiPackage "%OUT%\package-source.jar" || exit /b 1
del /q "%OUT%\package-source.jar"
goto :done

:cleanTarget
if exist "%OUT%" rmdir /s /q "%OUT%"
if exist "%UCI_JAR%" del /q "%UCI_JAR%"
if exist "%GUI_JAR%" del /q "%GUI_JAR%"
echo Removed the build output. The jars in %JAR_CACHE% were left alone.
goto :done

:done
endlocal
exit /b 0

:usage
echo Usage: build [target]
echo.
echo   uci        compile the UCI engine and package %UCI_JAR%
echo   gui        compile the interface and package %GUI_JAR%
echo   perft      compile PerftSuite
echo   tactical   compile TacticalSuite
echo   book       compile OpeningBook
echo   match      compile SelfPlayMatch
echo   stats      compile SearchStatisticsRun
echo   datagen    compile TrainingDataRun
echo   rescore    compile RescoreRun, which rescores converted Leela training data
echo   spsa       compile SpsaTuner, which tunes the search constants against the UCI jar
echo   docs       write the Javadoc to %OUT%\docs and report what doclint finds in the comments
echo   package    bundle the UCI engine with its own Java runtime as %PACKAGE_NAME%.exe and zip
echo              it in %OUT%\package; "build package <ref>" packages that revision, such as a
echo              release tag, instead of the working tree
echo   package-gui
echo              bundle the interface with its own Java runtime as %PACKAGE_GUI_NAME%.exe and zip
echo              it in %OUT%\package-gui; takes a revision as package does
echo   compare    play one revision against another, see "build compare" for its arguments
echo   all        every target above except docs, package, package-gui and compare, the default
echo   clean      remove %OUT% and both jars, leaving %JAR_CACHE%
exit /b 1

:compareUsage
echo Usage: build compare ^<first-ref^> [second-ref] [match options]
echo.
echo A ref is anything git resolves to a commit, such as a hash, a tag, a branch, or
echo HEAD~1. The first ref is engine A and the second is engine B. The word working
echo stands for the working tree and can be given in either position, so
echo "build compare working HEAD~1" plays an uncommitted change as engine A. Leaving
echo the second ref out plays the working tree as engine B. An argument beginning
echo with two dashes ends the refs, so "build compare HEAD~1 --pairs 500" reads
echo HEAD~1 as the first ref.
echo.
echo The figures and the sequential test are reported for engine A.
echo.
echo Every option after the refs is passed to %MATCH_MAIN% unchanged. Run that class
echo with --help for the options it takes.
echo.
echo The jar built from a revision is kept in %JAR_CACHE% under its hash and reused
echo the next time that revision is asked for. Delete the jar to force a rebuild.
echo Only revisions holding the uci target can be built this way.
exit /b 1

:compareTarget
shift
set "BASE_REF=%~1"
if not defined BASE_REF goto :compareUsage
if "!BASE_REF:~0,2!"=="--" goto :compareUsage
shift

set "TEST_REF="
if "%~1"=="" goto :compareCollect
set "NEXT_ARG=%~1"
if "!NEXT_ARG:~0,2!"=="--" goto :compareCollect
set "TEST_REF=%~1"
shift

:compareCollect
set "MATCH_ARGS="
:compareCollectLoop
if "%~1"=="" goto :compareStart
set "MATCH_ARGS=!MATCH_ARGS! "%~1""
shift
goto :compareCollectLoop

:compareStart
where git >nul 2>&1
if errorlevel 1 (
    echo No git was found on the path. The compare target checks a revision out to build it.
    exit /b 1
)
set "JAVA_LINE="
for /f "delims=" %%V in ('java -version 2^>^&1') do (
    if not defined JAVA_LINE set "JAVA_LINE=%%V"
)
if not defined JAVA_LINE (
    echo No java was found on the path. The engine processes are started with "java".
    exit /b 1
)
if not exist "%JAR_CACHE%" mkdir "%JAR_CACHE%"

call :buildSide "!BASE_REF!"
if errorlevel 1 exit /b 1
set "BASE_JAR=!SIDE_JAR!"
set "BASE_LABEL=!SIDE_LABEL!"

if not defined TEST_REF set "TEST_REF=working"
call :buildSide "!TEST_REF!"
if errorlevel 1 exit /b 1
set "TEST_JAR=!SIDE_JAR!"
set "TEST_LABEL=!SIDE_LABEL!"

call :buildSuite "match" "%MATCH_MAIN%" "src\engine\testing\SelfPlayMatch.java" || exit /b 1
echo [compare] engine A is !BASE_LABEL!
echo [compare] engine B is !TEST_LABEL!
echo [compare] the engines run under !JAVA_LINE!
java --add-modules %VECTOR_MODULE% -cp "%OUT%\match" %MATCH_MAIN% --engine-a "java --add-modules %VECTOR_MODULE% -jar !BASE_JAR!" --engine-b "java --add-modules %VECTOR_MODULE% -jar !TEST_JAR!" !MATCH_ARGS!
if errorlevel 1 exit /b 1
goto :done

:buildSide
rem %1 is a revision or the word working. Sets SIDE_JAR to the jar the side plays and
rem SIDE_LABEL to the name it is reported under.
if /i "%~1"=="working" goto :buildSideWorkingTree
call :buildRevision "%~1"
if errorlevel 1 exit /b 1
set "SIDE_JAR=!REV_JAR!"
set "SIDE_LABEL=!REV_SHA:~0,12!"
exit /b 0

:buildSideWorkingTree
call :buildUci || exit /b 1
set "SIDE_JAR=%UCI_JAR%"
set "SIDE_LABEL=working tree"
exit /b 0

:buildRevision
rem %1 is the revision to build. Sets REV_SHA to its hash and REV_JAR to the jar built from it.
set "REV_SHA="
for /f "delims=" %%S in ('git rev-list -n 1 "%~1" 2^>nul') do set "REV_SHA=%%S"
if not defined REV_SHA (
    echo Could not resolve %~1 to a commit.
    exit /b 1
)
set "REV_JAR=%JAR_CACHE%\!REV_SHA!.jar"
if exist "!REV_JAR!" (
    echo [compare] reusing the jar built from !REV_SHA:~0,12!
    exit /b 0
)
echo [compare] building !REV_SHA:~0,12!
call :buildInWorktree "!REV_SHA!" "!REV_JAR!" uci "%UCI_JAR%" || exit /b 1
exit /b 0

:buildInWorktree
rem %1 is a commit hash, %2 is the path the jar is copied to, %3 is the target that builds the jar
rem and %4 is the jar's name. Builds that target of the commit with its own build.bat in %WORKTREE%,
rem copies the jar to %2 and removes the worktree.
set "TREE_SHA=%~1"
if not exist "%OUT%" mkdir "%OUT%"
call :removeWorktree
git worktree add --detach "%WORKTREE%" %~1
if errorlevel 1 (
    echo Could not check !TREE_SHA:~0,12! out into a worktree.
    exit /b 1
)
pushd "%WORKTREE%" || exit /b 1
call build.bat %~3
set "REV_STATUS=!errorlevel!"
popd
if not "!REV_STATUS!"=="0" (
    call :removeWorktree
    echo The %~3 target failed in !TREE_SHA:~0,12!. A revision older than that target cannot be built this way.
    exit /b 1
)
copy /y "%WORKTREE%\%~4" "%~2" >nul
if errorlevel 1 (
    call :removeWorktree
    echo Could not copy the jar out of the worktree.
    exit /b 1
)
call :removeWorktree
exit /b 0

:removeWorktree
git worktree remove --force "%WORKTREE%" >nul 2>&1
if exist "%WORKTREE%" rmdir /s /q "%WORKTREE%"
git worktree prune >nul 2>&1
exit /b 0

:compile
rem %1 is the output subdirectory, %2 is the entry point source file.
if exist "%OUT%\%~1" rmdir /s /q "%OUT%\%~1"
mkdir "%OUT%\%~1"
"%JDK_BIN%javac" --release %RELEASE% --add-modules %VECTOR_MODULE% -nowarn -sourcepath src -d "%OUT%\%~1" "%~2"
if errorlevel 1 (
    echo Compilation of %~2 failed. This build targets Java %RELEASE%, so javac must report that version or later.
    exit /b 1
)
exit /b 0

:copyNetwork
rem %1 is the output subdirectory. Copies the evaluation network into it, where the engine reads
rem it as the classpath resource nets/default.nnue.
if not exist "%OUT%\%~1\nets" mkdir "%OUT%\%~1\nets"
copy /y nets\default.nnue "%OUT%\%~1\nets\default.nnue" >nul || exit /b 1
exit /b 0

:copyBook
rem %1 is the output subdirectory. Copies the opening book into it, where the interface reads it as
rem the classpath resource book/openings.txt.
if not exist "%OUT%\%~1\book" mkdir "%OUT%\%~1\book"
copy /y book\openings.txt "%OUT%\%~1\book\openings.txt" >nul || exit /b 1
exit /b 0

:copyArtwork
rem %1 is the output subdirectory. Copies the piece artwork into it, where the interface reads it
rem as the classpath resources art/simple/*.svg.
if not exist "%OUT%\%~1\art\simple" mkdir "%OUT%\%~1\art\simple"
copy /y art\simple\*.svg "%OUT%\%~1\art\simple\" >nul || exit /b 1
exit /b 0

:copyLegalNotices
rem %1 is the output subdirectory. Copies LICENSE and NOTICE into its META-INF, so the jar packaged
rem from it carries them.
if not exist "%OUT%\%~1\META-INF" mkdir "%OUT%\%~1\META-INF"
copy /y LICENSE "%OUT%\%~1\META-INF\LICENSE" >nul || exit /b 1
copy /y NOTICE "%OUT%\%~1\META-INF\NOTICE" >nul || exit /b 1
exit /b 0

:describeVersion
rem %1 is a revision, or nothing for the working tree. Sets BUILD_VERSION to the version git describe
rem gives from the newest release tag reachable from it, such as 4.1 on a tagged commit or
rem 4.1-6-g5fc78cb six commits later, ending in -dirty for a working tree with uncommitted changes.
rem Sets BUILD_NUMBER to that tag's number, such as 4.1. Leaves both empty when no tag is reachable.
set "BUILD_VERSION="
set "BUILD_NUMBER="
if "%~1"=="" (
    for /f "delims=" %%V in ('git describe --tags --match "v[0-9]*" --dirty 2^>nul') do set "BUILD_VERSION=%%V"
) else (
    for /f "delims=" %%V in ('git describe --tags --match "v[0-9]*" "%~1" 2^>nul') do set "BUILD_VERSION=%%V"
)
if not defined BUILD_VERSION exit /b 0
set "BUILD_VERSION=!BUILD_VERSION:~1!"
for /f "delims=-" %%N in ("!BUILD_VERSION!") do set "BUILD_NUMBER=%%N"
exit /b 0

:buildUci
echo [uci] compiling
call :compile "uci" "src\engine\uci\UciEngine.java" || exit /b 1
call :copyLegalNotices "uci" || exit /b 1
call :copyNetwork "uci" || exit /b 1
call :packageJar "uci" "%UCI_JAR%" %UCI_MAIN% || exit /b 1
exit /b 0

:buildGui
echo [gui] compiling
call :compile "gui" "src\engine\EngineDriver.java" || exit /b 1
call :copyLegalNotices "gui" || exit /b 1
call :copyNetwork "gui" || exit /b 1
call :copyArtwork "gui" || exit /b 1
call :copyBook "gui" || exit /b 1
call :packageJar "gui" "%GUI_JAR%" %GUI_MAIN% || exit /b 1
exit /b 0

:packageJar
rem %1 is the output subdirectory, %2 is the jar and %3 is its main class. Packages the subdirectory
rem as that jar, with the version of the working tree in its manifest if it has one.
call :describeVersion
if defined BUILD_VERSION (
    echo [%~1] packaging %~2 as version !BUILD_VERSION!
    > "%OUT%\%~1.manifest" echo Implementation-Version: !BUILD_VERSION!
    "%JDK_BIN%jar" --create --file "%~2" --main-class %3 --manifest "%OUT%\%~1.manifest" -C "%OUT%\%~1" .
) else (
    echo [%~1] packaging %~2 without a version, as no release tag is reachable
    "%JDK_BIN%jar" --create --file "%~2" --main-class %3 -C "%OUT%\%~1" .
)
if errorlevel 1 exit /b 1
exit /b 0

:buildDocs
rem Writes the Javadoc for every class, private members included, to %OUT%\docs. Doclint reports
rem each missing or malformed comment as a warning or an error, and every one is printed.
echo [docs] writing the Javadoc
if exist "%OUT%\docs" rmdir /s /q "%OUT%\docs"
"%JDK_BIN%javadoc" --release %RELEASE% --add-modules %VECTOR_MODULE% -sourcepath src -subpackages engine -d "%OUT%\docs" -private -author -Xdoclint:all -Xmaxwarns 100000 -Xmaxerrs 100000 -quiet
if errorlevel 1 (
    echo [docs] doclint found errors. The pages in %OUT%\docs may be incomplete.
    exit /b 1
)
echo [docs] open %OUT%\docs\index.html
exit /b 0

:buildPackageSource
rem %1 is a revision, %2 is the target that builds the jar to bundle and %3 is that jar's name.
rem Builds the jar of that revision as %OUT%\package-source.jar and sets the version to name the
rem package for.
set "PACKAGE_SHA="
for /f "delims=" %%S in ('git rev-list -n 1 "%~1" 2^>nul') do set "PACKAGE_SHA=%%S"
if not defined PACKAGE_SHA (
    echo Could not resolve %~1 to a commit.
    exit /b 1
)
echo [package] building !PACKAGE_SHA:~0,12! from %~1
call :buildInWorktree "!PACKAGE_SHA!" "%OUT%\package-source.jar" %~2 "%~3" || exit /b 1
call :describeVersion "!PACKAGE_SHA!"
exit /b 0

:buildPackage
rem %1 is the UCI jar to bundle. Makes %PACKAGE_NAME%.exe, a console program, from it.
call :preparePackage "%OUT%\package" "%PACKAGE_NAME%" "%~1" "%UCI_JAR%" "%PACKAGE_MODULES%" || exit /b 1
echo [package] building %PACKAGE_NAME%.exe version !BUILD_VERSION!
"%JDK_BIN%jpackage" --type app-image --name %PACKAGE_NAME% --app-version !BUILD_NUMBER! --input "%PACKAGE_DIR%\input" --main-jar %UCI_JAR% --main-class %UCI_MAIN% --runtime-image "%PACKAGE_DIR%\runtime" --java-options "--add-modules %VECTOR_MODULE%" --java-options "%PACKAGE_HEAP%" --win-console --dest "%PACKAGE_DIR%\image"
if errorlevel 1 exit /b 1
call :finishPackage "%PACKAGE_NAME%"
exit /b !errorlevel!

:buildGuiPackage
rem %1 is the GUI jar to bundle. Makes %PACKAGE_GUI_NAME%.exe, which opens no console, from it.
call :preparePackage "%OUT%\package-gui" "%PACKAGE_GUI_STEM%" "%~1" "%GUI_JAR%" "%PACKAGE_GUI_MODULES%" || exit /b 1
echo [package] building %PACKAGE_GUI_NAME%.exe version !BUILD_VERSION!
"%JDK_BIN%jpackage" --type app-image --name "%PACKAGE_GUI_NAME%" --description "%PACKAGE_GUI_NAME%" --vendor "Aaron Ho" --copyright "Copyright (c) 2023-2026 Aaron Ho" --icon "%PACKAGE_GUI_ICON%" --app-version !BUILD_NUMBER! --input "%PACKAGE_DIR%\input" --main-jar %GUI_JAR% --main-class %GUI_MAIN% --runtime-image "%PACKAGE_DIR%\runtime" --java-options "--add-modules %VECTOR_MODULE%" --dest "%PACKAGE_DIR%\image"
if errorlevel 1 exit /b 1
call :finishPackage "%PACKAGE_GUI_NAME%"
exit /b !errorlevel!

:preparePackage
rem %1 is the directory to build the package in, %2 is the start of the package's name, %3 is the
rem jar to bundle, %4 is the name to bundle it under and %5 lists the runtime's modules. Empties the
rem directory, puts the jar, its LICENSE and NOTICE and a Java runtime in it, and names the package
rem for the version :describeVersion last set.
if not defined BUILD_VERSION (
    echo No release tag is reachable from the revision being packaged, so it has no version.
    exit /b 1
)
set "PACKAGE_DIR=%~1"
set "PACKAGE_STEM=%~2-!BUILD_VERSION!-windows-x64"
if exist "%PACKAGE_DIR%" rmdir /s /q "%PACKAGE_DIR%"
if exist "%PACKAGE_DIR%" (
    echo Could not empty %PACKAGE_DIR%. Close the program that was started from it.
    exit /b 1
)
mkdir "%PACKAGE_DIR%\input"
mkdir "%PACKAGE_DIR%\notices"
copy /y "%~3" "%PACKAGE_DIR%\input\%~4" >nul || exit /b 1
"%SystemRoot%\System32\tar.exe" -x -f "%PACKAGE_DIR%\input\%~4" -C "%PACKAGE_DIR%\notices" META-INF/LICENSE META-INF/NOTICE
if errorlevel 1 (
    echo The jar does not carry META-INF/LICENSE and META-INF/NOTICE.
    exit /b 1
)
echo [package] linking the runtime
"%JDK_BIN%jlink" --add-modules %~5 --strip-debug --no-man-pages --no-header-files --output "%PACKAGE_DIR%\runtime"
if errorlevel 1 exit /b 1
exit /b 0

:finishPackage
rem %1 is the name of the program jpackage made. Adds the LICENSE and NOTICE to the folder holding
rem it, names the folder for the package and zips it.
move "%PACKAGE_DIR%\image\%~1" "%PACKAGE_DIR%\%PACKAGE_STEM%" >nul || exit /b 1
rmdir "%PACKAGE_DIR%\image"
copy /y "%PACKAGE_DIR%\notices\META-INF\LICENSE" "%PACKAGE_DIR%\%PACKAGE_STEM%\LICENSE" >nul || exit /b 1
copy /y "%PACKAGE_DIR%\notices\META-INF\NOTICE" "%PACKAGE_DIR%\%PACKAGE_STEM%\NOTICE" >nul || exit /b 1
echo [package] zipping %PACKAGE_STEM%.zip
"%SystemRoot%\System32\tar.exe" -a -c -f "%PACKAGE_DIR%\%PACKAGE_STEM%.zip" -C "%PACKAGE_DIR%" "%PACKAGE_STEM%"
if errorlevel 1 exit /b 1
echo [package] wrote %PACKAGE_DIR%\%PACKAGE_STEM%\%~1.exe and %PACKAGE_DIR%\%PACKAGE_STEM%.zip
exit /b 0

:buildSuite
rem %1 is the output subdirectory, %2 is the main class, %3 is the entry point source file.
echo [%~1] compiling
call :compile "%~1" "%~3" || exit /b 1
call :copyNetwork "%~1" || exit /b 1
echo [%~1] run from this directory with: java --add-modules %VECTOR_MODULE% -cp "%OUT%\%~1" %~2
exit /b 0