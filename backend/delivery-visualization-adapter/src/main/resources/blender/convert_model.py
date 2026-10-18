# BIM-LW1B isolated conversion script. It never reads platform paths directly.
import math
import os
import sys

import bpy
from mathutils import Vector


def args_after_separator():
    if "--" not in sys.argv:
        raise RuntimeError("missing arguments")
    return sys.argv[sys.argv.index("--") + 1:]


def import_model(source_path, source_format):
    if source_format == "OBJ":
        bpy.ops.wm.obj_import(filepath=source_path)
    elif source_format == "FBX":
        bpy.ops.import_scene.fbx(filepath=source_path, use_image_search=False)
    elif source_format == "STL":
        bpy.ops.wm.stl_import(filepath=source_path)
    else:
        raise RuntimeError("unsupported source format")


def mesh_objects():
    return [item for item in bpy.context.scene.objects if item.type == "MESH"]


def normalize(objects):
    points = [item.matrix_world @ Vector(corner) for item in objects for corner in item.bound_box]
    if not points:
        raise RuntimeError("model has no geometry")
    minimum = Vector((min(point.x for point in points), min(point.y for point in points), min(point.z for point in points)))
    maximum = Vector((max(point.x for point in points), max(point.y for point in points), max(point.z for point in points)))
    center = (minimum + maximum) * 0.5
    extent = max((maximum - minimum).x, (maximum - minimum).y, (maximum - minimum).z)
    if not math.isfinite(extent) or extent <= 0:
        raise RuntimeError("model extent is invalid")
    scale = 2.0 / extent
    for item in objects:
        item.location = (item.location - center) * scale
        item.scale = item.scale * scale


def reduce_faces(objects, target_faces):
    total = sum(len(item.data.polygons) for item in objects)
    if total <= target_faces or total <= 0:
        return
    ratio = max(min(target_faces / total, 1.0), 0.01)
    for item in objects:
        if len(item.data.polygons) < 20:
            continue
        modifier = item.modifiers.new(name="LW1B_DECIMATE", type="DECIMATE")
        modifier.ratio = ratio
        bpy.context.view_layer.objects.active = item
        bpy.ops.object.modifier_apply(modifier=modifier.name)


def add_camera_and_lights():
    bpy.ops.object.camera_add(location=(3.2, -3.2, 2.5), rotation=(math.radians(67), 0, math.radians(43)))
    camera = bpy.context.object
    bpy.context.scene.camera = camera
    direction = Vector((0, 0, 0)) - camera.location
    camera.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    bpy.ops.object.light_add(type="AREA", location=(4, -3, 6))
    bpy.context.object.data.energy = 1000
    bpy.context.object.data.shape = "DISK"
    bpy.context.object.data.size = 5
    bpy.ops.object.light_add(type="AREA", location=(-4, 2, 3))
    bpy.context.object.data.energy = 700
    bpy.context.object.data.size = 4


def render_thumbnail(path):
    scene = bpy.context.scene
    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = 512
    scene.render.resolution_y = 512
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.filepath = path
    if scene.world is None:
        scene.world = bpy.data.worlds.new("LW1B_World")
    scene.world.color = (0.035, 0.05, 0.075)
    bpy.ops.render.render(write_still=True)


def main():
    source_path, source_format, glb_path, thumbnail_path, target_faces = args_after_separator()
    bpy.ops.wm.read_factory_settings(use_empty=True)
    import_model(source_path, source_format.upper())
    objects = mesh_objects()
    if not objects:
        raise RuntimeError("model has no mesh objects")
    normalize(objects)
    reduce_faces(objects, max(int(target_faces), 100))
    bpy.ops.export_scene.gltf(filepath=glb_path, export_format="GLB", export_apply=True)
    add_camera_and_lights()
    render_thumbnail(thumbnail_path)
    if not os.path.isfile(glb_path) or not os.path.isfile(thumbnail_path):
        raise RuntimeError("conversion output is missing")


main()
