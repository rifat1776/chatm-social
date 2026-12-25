#!/usr/bin/env python3
"""Manual AndroidManifest merger for plain-javac build (no Gradle).

Merges library AAR manifests (extracted under build/aar/*) into the app
manifest: permissions, queries, and <application> children
(activity/service/receiver/provider/meta-data/property), de-duplicated
by android:name, app entries win. tools:node="remove" entries are
honoured, ${applicationId} is substituted, tools:* attrs stripped.
Usage: merge_manifest.py <app_manifest> <aar_dir> <out_manifest>
"""
import copy
import glob
import os
import sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"
ET.register_namespace("android", ANDROID)
APP_ID = "com.rifat.chatmsocial"


def aname(el):
    return el.get("{%s}name" % ANDROID)


def clean(el):
    for k in list(el.attrib):
        if k.startswith("{%s}" % TOOLS):
            del el.attrib[k]
        elif isinstance(el.attrib[k], str):
            el.attrib[k] = el.attrib[k].replace("${applicationId}", APP_ID)
    for child in el:
        clean(child)
    return el


def main():
    app_path, aar_dir, out_path = sys.argv[1], sys.argv[2], sys.argv[3]
    tree = ET.parse(app_path)
    root = tree.getroot()
    app_el = root.find("application")

    def existing(parent, tag):
        return {aname(e) for e in parent.findall(tag) if aname(e)}

    perms = existing(root, "uses-permission")
    queries_el = root.find("queries")
    if queries_el is None:
        queries_el = ET.SubElement(root, "queries")
    seen_queries = set()
    app_children = {}
    for tag in ("activity", "activity-alias", "service", "receiver",
                "provider", "meta-data", "property"):
        app_children[tag] = existing(app_el, tag)

    removed_perms = set()
    for mf in sorted(glob.glob(os.path.join(aar_dir, "*", "AndroidManifest.xml"))):
        try:
            lib = ET.parse(mf).getroot()
        except Exception as e:
            print("skip manifest", mf, e)
            continue
        for el in lib.findall("uses-permission"):
            if el.get("{%s}node" % TOOLS) == "remove":
                removed_perms.add(aname(el))
                continue
            if aname(el) and aname(el) not in perms:
                perms.add(aname(el))
                root.insert(2, clean(copy.deepcopy(el)))
        lib_q = lib.find("queries")
        if lib_q is not None:
            for el in lib_q:
                key = ET.tostring(el)
                if key not in seen_queries:
                    seen_queries.add(key)
                    queries_el.append(clean(copy.deepcopy(el)))
        lib_app = lib.find("application")
        if lib_app is None:
            continue
        for el in lib_app:
            tag = el.tag.split("}")[-1]
            if tag not in app_children:
                continue
            if el.get("{%s}node" % TOOLS) == "remove":
                continue
            name = aname(el)
            # androidx.startup provider: merge meta-data children instead
            if tag == "provider" and name in app_children[tag]:
                for existing_el in app_el.findall("provider"):
                    if aname(existing_el) == name:
                        have = {aname(m) for m in existing_el.findall("meta-data")}
                        for m in el.findall("meta-data"):
                            if aname(m) not in have:
                                existing_el.append(clean(copy.deepcopy(m)))
                continue
            if name and name not in app_children[tag]:
                app_children[tag].add(name)
                app_el.append(clean(copy.deepcopy(el)))
            elif not name:
                app_el.append(clean(copy.deepcopy(el)))

    # Honour tools:node=remove for permissions not declared by the app
    # itself (app manifest wins for its own declarations).
    app_declared = set()
    for el in ET.parse(app_path).getroot().findall("uses-permission"):
        app_declared.add(aname(el))
    for el in list(root.findall("uses-permission")):
        if aname(el) in removed_perms and aname(el) not in app_declared:
            root.remove(el)

    tree.write(out_path, encoding="utf-8", xml_declaration=True)
    print("merged manifest ->", out_path)


if __name__ == "__main__":
    main()
