# linkja-matching
Code to match patients across multiple hospitals

## Building
linkja-matching was tested under Java JDK 25 (specifically [Adoptium Temurin JDK](https://adoptium.net/temurin/releases)). It can be opened from within an IDE like Eclipse or IntelliJ IDEA and compiled, or compiled from the command line using [Maven](https://maven.apache.org/).

The unit tests call the native [linkja-crypto](https://github.com/MRAIA-ORG/linkja-crypto) library. Compile that library first, as its README says, with the `linkja-crypto` folder adjacent to this folder. Then, from this folder:

`mvn clean package -Dnative.lib.dir=../linkja-crypto/target`

This compiles the code and runs all unit tests. It puts an executable JAR with all dependency JARs in the `target` folder, e.g. `target/Matching-1.3.0-mac-aarch64-jar-with-dependencies.jar`. The platform name in the file name matches `javafx.classifier`. If you do not give `native.lib.dir`, the tests look for the library in the `lib` folder. The tests fail when they cannot load the library.

The GUI uses JavaFX, and JavaFX has one set of JARs per platform. The JAR you build holds the JavaFX files of one platform only, so `--gui` runs only on that platform. Command-line matching and `--decrypt` run from any of the JARs. By default the JAR gets the JavaFX files of the machine you build on. To pick a platform, pass `-Djavafx.classifier` with a platform value, e.g. for an Apple Silicon Mac:

`mvn clean package -Djavafx.classifier=mac-aarch64`

The values are `win` (Windows x64), `linux` (Linux x64), `linux-aarch64` (Linux arm64), `mac` (macOS x86_64), and `mac-aarch64` (macOS arm64).

Linux and Windows on arm64 have no default. On Linux arm64, pass `-Djavafx.classifier=linux-aarch64`. JavaFX has no Windows arm64 build, so `--gui` does not run there. On Windows arm64, pass `-Djavafx.classifier=win` to make a command-line JAR.

CI runs the build on each pull request. See `.github/workflows/ci.yml`.

## Program Use
You can run the executable JAR file for your platform using the standard Java command, e.g. on Windows:
`java -jar Matching-1.3.0-win-jar-with-dependencies.jar`

The program has two modes: command line, and a GUI.  By default it will run as a command line application.  If you would like to use the GUI, specify `--gui` from the command line.

### Loading

The load step stores the rows of each input file in `data/input`, then rebuilds `GlobalMatch`.

- Each file replaces all prior rows of the same `siteId` and `projectId` in `InclusionPatients` and `ExclusionPatients`. This happens inside the database transaction of the file. Rows of other sites and projects stay.
- When a file replaces prior rows, the log gives the number of rows removed from each table, with the site and project.
- If a file fails partway, the transaction rolls back and all prior rows stay. The file stays in `data/input`.
- A file with no valid row (e.g. only a header) removes nothing.
- A row written to the `.bad` file is not stored. If the same file replaces that site and project, the prior row of that patient is still removed.
- Put only one input file for each `siteId` and `projectId` in `data/input` for one load run. A second file for the same pair replaces the rows of the first.
- A load resets the Global IDs in `GlobalMatch` to `0`. Run the match step again before you make a report.

### Reports

If a site ID or project ID starts with `=`, `+`, `-`, `@`, a tab, or a carriage return, the report puts a single quote (`'`) before it. A spreadsheet program then shows the value as text and does not run it as a formula. For example, site ID `-01` is `'-01` in the report. The database keeps the original value, so use the original value with `--report`, e.g. `--report -01`.

A spreadsheet program can change or remove this single quote when you save the report again. For each later step, use the report file that the program wrote, not a copy that a spreadsheet program saved.

### File permissions

On Linux and macOS, only the user who runs the program can read and write these files (mode `0600`):

- the decrypted `.csv` and `.csv.part` files
- the SQLite database and its journal
- the `.bad` files, the log files, and the reports
- the copies of the input files in `data/processed`

If one of these files from an older run is open to other users, the program removes that access when it next writes to the file. If it cannot do this (e.g. a different user owns the file), it does not write to the file.

A second user of a shared project folder loses access to these files. If more than one person runs the matching of a project, run it under one dedicated account. Windows does not use these permissions, so nothing changes there.

### Decryption

You can run the executable JAR file (the one including `with-dependencies` in the file name) using the standard Java command:
`java -jar <JAR path>`

For decryption, linkja-matching uses a special C library (.dll/.dylib/.so, depending on your operating system).  You will need to tell Java where to find this library when you try to run the program.  Otherwise, you will get an error:

```
Unable to load the native linkjacrypto library: no linkjacrypto in java.library.path: ...
Run Java with -Djava.library.path=<folder> pointing to the folder that holds the linkjacrypto library.
```

The library may be placed in any directory found by the Java library path.  If you would like to specify the library, you can include the `-Djava.library.path=` option when running the program.
This can be the same directory as the linkja-matching JAR file (e.g., `-Djava.library.path=.`).

Decryption needs only the public build of the library, because it does not call `createSecureHash`. The library files in the `lib` folder of this repository are an old build: the macOS one does not run on Apple Silicon. To compile the public build, use the `develop` branch of [linkja-crypto](https://github.com/MRAIA-ORG/linkja-crypto). It needs OpenSSL 3, CMake and cmocka (e.g. `brew install openssl@3 cmake cmocka`). From the linkja-crypto folder on macOS:

```
export JAVA_HOME="$(/usr/libexec/java_home -F -v 25 2>/dev/null || brew --prefix openjdk@25)"
cmake . -DINCLUDE_SECRETS=OFF -DCMAKE_BUILD_TYPE=Release -DOPENSSL_ROOT_DIR="$(brew --prefix openssl@3)"
make linkjacrypto
```

On Linux, leave out `-DOPENSSL_ROOT_DIR`. The library is then in the `target` folder of linkja-crypto.

All sites of a project must use hashing libraries built with the same secret. Builds for different platforms can share one secret when they use the same `linkja_secret.h`. A new compile without that file makes a new secret. Before it writes any CSV file, `--decrypt` compares the library signature in each hash file header in `data/input`. It stops when the files have different signatures. This check sees only the files of one `--decrypt` run.

Newer versions of linkja-hashing write a `.meta` file next to each hash file, e.g. `hashes_1_Project_20260516142804.enc.meta`. Put it next to its hash file in `data/input`. If you rename the hash file, rename the `.meta` file too. Before it writes any CSV file, `--decrypt` checks these files:

- If the hash file does not match the checksum in its `.meta` file, one of the two is damaged. `--decrypt` refuses that hash file and continues with the others. It does the same for a `.meta` file that is empty or that it cannot use. Ask the site to send both files again.
- If the sites used different hashing settings or reference lists, `--decrypt` lists the files in groups and stops. It writes no CSV file. All sites must run linkja-hashing again with the same version and settings.
- If only the linkja-hashing version is different, `--decrypt` gives a warning and continues.
- A hash file with no `.meta` file, e.g. from an older version, works as before. If other files of the run have one, a warning names the files that were not checked.

The checksum finds damage only. It does not stop a person who changes the two files on purpose. The comparison of settings and versions sees only the files of one `--decrypt` run.

`--decrypt` checks each hash file before it writes a CSV file. If a hash file is damaged (e.g. a bad header, wrong private key, bad block, wrong block count, or wrong checksum), `--decrypt` writes no CSV file for it. It continues with the other files, lists every failed file at the end, and exits with a non-zero status. A run that stops because the native library is missing names no files.

While it decrypts one file, `--decrypt` writes rows to a temporary `.csv.part` file and moves it to `.csv` only after the whole file passes. When decryption fails after it starts on a file, `--decrypt` deletes that `.csv.part` file if the folder is writable. In a folder that the run cannot write to, the `.csv.part` file can stay and hold decrypted rows. When the file is damaged, the failure list does not name that `.csv.part` file. The load step reads only `.csv` files, so it ignores `.csv.part` files.

A run that stops abruptly (e.g. a killed process or power loss) can leave a `.csv.part` file in `data/input`. A leftover `.csv.part` file is removed only when a later run starts to decrypt that file, whether that run passes or fails. It stays after a header that cannot be read, has too many columns, or overflows the block count, a failed `.meta` check, a signature or settings stop, or a missing native library.

When decryption fails for a file or stops for different library signatures or settings, any older `.csv` file already in `data/input` stays unchanged, and the failure output names it. A later load step still reads that older `.csv` file, so move it out of `data/input` before loading.

`--decrypt` replaces `--suffix` only at the end of the file name. A hash file whose own name holds `.enc` twice now writes a different CSV file name than older runs, so move any older CSV away before loading.

Note that where files are used for input, they can be specified as a relative or absolute path.

Decryption uses the following parameters, all of which are required:

```
--decrypt            Enables the decryption mode
--directory          The root directory of the project.  The program assumes the project structure
                     follows our convention of a `data/input` sub folder under which the encrypted files
                     are stored.  Relative --decryptionKey paths are resolved from this directory.
--prefix             The prefix of all encrypted file names (e.g., hashes)
--suffix             The suffix (extension) of all encrypted file names (e.g., .enc).
                     It is recommended to include the '.' in the extension.
--decryptionKey      The path to the RSA private key to decrypt the files.  This should be the private
                     part of the public key shared with each hashing site.  Pass a path relative to
                     --directory (e.g., private.key) or an absolute path.  A path starting with a
                     leading separator (/ on Linux/macOS or \ on Windows) is resolved from the root,
                     not under --directory.
```

**Example**

Given the following project structure:

```
C:\Projects\Project1\
                     private.key
                     data\
                          input\
                                hashes_1_Linkja Project_20200516142804.enc
                                hashes_2_Linkja Project_20200516142804.enc
```

The following command would be used to decrypt the two files. It writes one CSV file beside each `.enc` file:

```
java -Djava.library.path=. -jar Matching-1.3.0-win-jar-with-dependencies.jar --decrypt
  --directory C:\Projects\Project1 --prefix hashes --suffix .enc
  --decryptionKey private.key

```
