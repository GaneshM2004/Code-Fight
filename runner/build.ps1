$ErrorActionPreference = 'Stop'
foreach ($target in @('runtime','gcc','javac','jvm','pypy')) {
    docker build --target $target --tag "codefight-$target" $PSScriptRoot
    if ($LASTEXITCODE -ne 0) { throw "Image build failed for $target" }
}
docker image inspect --format '{{.Id}}' codefight-runtime codefight-gcc codefight-javac codefight-jvm codefight-pypy
if ($LASTEXITCODE -ne 0) { throw 'Image verification failed' }
