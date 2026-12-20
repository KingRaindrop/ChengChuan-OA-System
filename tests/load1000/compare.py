"""Diagnostic run. Recompile only PeopleAssets into the disposable test directory."""
import hashlib
import os
import subprocess
from company import Host, ROOT, run
from run import run_all


class DiagnosticHost(Host):
    variant = "isolated-asset-read-control"

    def __init__(self, work):
        super().__init__(work)
        origin=ROOT/"server/src/main/java/com/group/oa/PeopleAssets.java"
        text=origin.read_text(encoding="utf8")
        # Preserve strict site checks on all writes. No configured site -> SQL NULL
        # for STOCK comparisons only. The existing personal custody predicate is unchanged.
        edits=[
            ("private static String site(Actor worker) {", """private static String site(Actor worker) {
        String site = siteForRead(worker);
        if (site == null) throw denied();
        return site;
    }

    private static String siteForRead(Actor worker) {"""),
            ("default -> throw denied();","default -> null;"),
            ("ROW,site(actor),actor.personId()", "ROW,siteForRead(actor),actor.personId()"),
        ]
        for old,new in edits:
            if text.count(old)!=1:
                raise RuntimeError("Pilot source changed; inspect the diagnostic before re-running")
            text=text.replace(old,new)
        patch=work/"control"/"PeopleAssets.java"
        patch.parent.mkdir()
        patch.write_text(text,encoding="utf8")
        self.control_sha=hashlib.sha256(text.encode()).hexdigest()
        subprocess.run(["javac","-encoding","UTF-8","-proc:none","-cp",self.application_cp,
                        "-d",str(patch.parent),str(patch)],cwd=work,check=True)
        self.application_cp=os.pathsep.join([str(patch.parent),self.application_cp])


if __name__=="__main__":
    run(run_all, DiagnosticHost)
