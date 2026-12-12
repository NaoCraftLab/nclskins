package com.naocraftlab.skins.buildlogic

import org.objectweb.asm.*
import org.objectweb.asm.tree.*

import static org.objectweb.asm.Opcodes.*

final class PreAlphaSkinCaptureVerifier {
    static boolean publicDuckLinks(byte[] interfaceBytes) {
        ClassReader reader = new ClassReader(interfaceBytes)
        int requiredType = Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT
        int forbiddenType = Opcodes.ACC_FINAL | Opcodes.ACC_ANNOTATION | Opcodes.ACC_ENUM
        if ((reader.access & requiredType) != requiredType || (reader.access & forbiddenType) != 0
                || reader.superName != 'java/lang/Object' || reader.interfaces.length != 0) return false
        Map<String, String> requiredMethods = [
                'nclskins$rememberUnmodifiedSkinPixels': '([I)V',
                'nclskins$takeUnmodifiedSkinPixels': '()[I'
        ]
        Set<String> found = [] as Set<String>
        boolean[] valid = [true] as boolean[]
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            MethodVisitor visitMethod(int access, String name, String descriptor,
                                      String signature, String[] exceptions) {
                int required = Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT
                int forbidden = Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED | Opcodes.ACC_STATIC
                        | Opcodes.ACC_FINAL | Opcodes.ACC_NATIVE
                if (requiredMethods[name] != descriptor || (access & required) != required
                        || (access & forbidden) != 0 || !found.add(name)) valid[0] = false
                null
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        valid[0] && found == requiredMethods.keySet()
    }

    static boolean injectedAtHead(byte[] bytes, String handler, String targetMethod) {
        int[] handlers = [0] as int[]
        boolean[] method = [false] as boolean[]
        boolean[] head = [false] as boolean[]
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            MethodVisitor visitMethod(int access, String name, String methodDescriptor,
                                      String signature, String[] exceptions) {
                if (name != handler) return null
                handlers[0]++
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        if (annotation != 'Lorg/spongepowered/asm/mixin/injection/Inject;') return null
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            AnnotationVisitor visitArray(String key) {
                                if (key == 'method') return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    void visit(String ignored, Object value) {
                                        if (value == targetMethod) method[0] = true
                                    }
                                }
                                if (key == 'at') return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    AnnotationVisitor visitAnnotation(String ignored, String atType) {
                                        if (atType != 'Lorg/spongepowered/asm/mixin/injection/At;') return null
                                        return new AnnotationVisitor(Opcodes.ASM9) {
                                            @Override
                                            void visit(String field, Object value) {
                                                if (field == 'value' && value == 'HEAD') head[0] = true
                                            }
                                        }
                                    }
                                }
                                null
                            }
                        }
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        handlers[0] == 1 && method[0] && head[0]
    }

    static boolean wrappedBeforeOriginal(byte[] bytes, String target, String capture, String handler = 'nclskins$raw') {
        boolean[] annotated = [false] as boolean[]
        List<String> calls = []
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                if (name != handler) return null
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        if (annotation != 'Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;') return null
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override AnnotationVisitor visitArray(String key) {
                                if (key != 'method') return null
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override void visit(String ignored, Object value) {
                                        if (value.toString().startsWith(target + '(')) annotated[0] = true
                                    }
                                }
                            }
                        }
                    }
                    @Override void visitMethodInsn(int opcode, String owner, String called, String calledDescriptor, boolean itf) {
                        calls.add(owner + '.' + called)
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        int raw = calls.findIndexOf { it.endsWith('.' + capture) }
        int original = calls.indexOf('com/llamalad7/mixinextras/injector/wrapoperation/Operation.call')
        annotated[0] && raw >= 0 && original > raw
    }

    static boolean providerRegistrationStages(byte[] bytes) {
        if (!wrappedBeforeOriginal(bytes, 'processLegacySkin', 'nclskins$rememberUnmodifiedSkinPixels')) return false
        Set<String> handlers = [] as Set<String>
        List<String> publicationSites = []
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                handlers.add(name)
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    void visitMethodInsn(int opcode, String owner, String called, String desc, boolean isInterface) {
                        if (owner == 'com/naocraftlab/skins/runtime/CapeProjection' && called == 'skinTextureReady') {
                            publicationSites.add(name)
                        }
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
        handlers.contains('ncl$registerSkinProvider') && !handlers.contains('nclskins$captureSkinPixels')
                && publicationSites == ['ncl$publishRegisteredSkin']
    }

    static boolean modernStages(Map<String, byte[]> entries, boolean intermediary) {
        String base = 'com/naocraftlab/skins/compat/client/identifier/'
        String downloader = base + 'mixin/SkinTextureDownloaderProviderMixin'
        String manager = base + 'mixin/TextureManagerRegistrationMixin'
        String constructor = base + 'mixin/DynamicTextureRegistrationMixin'
        String carrier = base + 'mixin/NativeImageSneakyPixelsMixin'
        List<String> owners = [downloader, manager, constructor, carrier]
        if (!owners.every { entries.containsKey(it + '.class') }) return false
        Map<String, ClassNode> classes = [:]
        owners.each { String name ->
            ClassNode node = new ClassNode(ASM9)
            new ClassReader(entries[name + '.class']).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)
            classes[name] = node
        }
        if (classes.any { name, node -> node.name != name }) return false
        String image = intermediary ? 'net/minecraft/class_1011' : 'com/mojang/blaze3d/platform/NativeImage'
        String location = intermediary ? 'net/minecraft/class_2960' : 'net/minecraft/resources/Identifier'
        String texture = intermediary ? 'net/minecraft/class_1044' : 'net/minecraft/client/renderer/texture/AbstractTexture'
        String dynamicTexture = intermediary ? 'net/minecraft/class_1043' : 'net/minecraft/client/renderer/texture/DynamicTexture'
        String textureManager = intermediary ? 'net/minecraft/class_1060' : 'net/minecraft/client/renderer/texture/TextureManager'
        if (!mixinTarget(classes[downloader], intermediary ? 'net/minecraft/class_10538' : 'net/minecraft/client/renderer/texture/SkinTextureDownloader')
                || !mixinTarget(classes[manager], textureManager)
                || !mixinTarget(classes[constructor], dynamicTexture)
                || !mixinTarget(classes[carrier], image)) return false
        String operation = 'com/llamalad7/mixinextras/injector/wrapoperation/Operation'
        String lifecycle = 'com/naocraftlab/skins/client/NativePlayerSkinLifecycle'
        String state = lifecycle + '$State'
        String duck = base + 'SneakyUnmodifiedSkinPixels'
        String pair = "(L${location};L${texture};)"
        String original = '([Ljava/lang/Object;)Ljava/lang/Object;'
        String pixels = "()L${image};"
        String process = (intermediary ? 'method_65863' : 'processLegacySkin') + "(L${image};Ljava/lang/String;)L${image};"
        String register = (intermediary ? 'method_4616' : 'register') + pair + 'V'
        String getPixels = intermediary ? 'method_4525' : 'getPixels'
        Closure call = { String type, String name, String desc, int opcode = INVOKEVIRTUAL ->
            [opcode, type, name, desc, opcode == INVOKEINTERFACE]
        }
        MethodNode raw = unique(classes[downloader], 'nclskins$raw', "(L${image};Ljava/lang/String;L${operation};)L${image};")
        if (!wrap(raw, process) || !role(raw,
                [ALOAD, INVOKESTATIC, ALOAD, ICONST_2, ANEWARRAY, DUP, ICONST_0, ALOAD, AASTORE, DUP, ICONST_1, ALOAD, AASTORE, INVOKEINTERFACE, CHECKCAST, ARETURN],
                [0, 2, 0, 1], [:],
                [call(downloader, 'nclskins$rememberUnmodifiedSkinPixels', "(L${image};)V", INVOKESTATIC), call(operation, 'call', original, INVOKEINTERFACE)])) return false
        if (types(raw) != [[ANEWARRAY, 'java/lang/Object'], [CHECKCAST, image]]) return false
        MethodNode remember = unique(classes[downloader], 'nclskins$rememberUnmodifiedSkinPixels', "(L${image};)V")
        if (remember == null) return false
        List<MethodInsnNode> remembered = instructions(remember).findAll { it instanceof MethodInsnNode } as List<MethodInsnNode>
        if (remembered.collect { [it.owner, it.name, it.desc] } != [
                [image, intermediary ? 'method_4307' : 'getWidth', '()I'],
                [image, intermediary ? 'method_4323' : 'getHeight', '()I'],
                [image, intermediary ? 'method_61940' : 'getPixel', '(II)I'],
                [duck, 'nclskins$rememberUnmodifiedSkinPixels', '([I)V']]) return false
        List<AbstractInsnNode> copy = instructions(remember)
        if (!role(remember,
                [ALOAD, IFNULL, ALOAD, INVOKEVIRTUAL, BIPUSH, IF_ICMPNE, ALOAD, INVOKEVIRTUAL, BIPUSH, IF_ICMPNE, SIPUSH, NEWARRAY, ASTORE, ICONST_0, ISTORE, ILOAD, BIPUSH, IF_ICMPGE, ICONST_0, ISTORE, ILOAD, BIPUSH, IF_ICMPGE, ALOAD, ILOAD, BIPUSH, IMUL, ILOAD, IADD, ALOAD, ILOAD, ILOAD, INVOKEVIRTUAL, IASTORE, IINC, GOTO, IINC, GOTO, ALOAD, CHECKCAST, ALOAD, INVOKEINTERFACE, RETURN],
                [0, 0, 0, 1, 2, 2, 3, 3, 1, 2, 3, 0, 3, 2, 0, 1], [1: 42, 5: 42, 9: 42, 17: 38, 22: 36, 35: 20, 37: 15],
                [call(image, intermediary ? 'method_4307' : 'getWidth', '()I'), call(image, intermediary ? 'method_4323' : 'getHeight', '()I'),
                 call(image, intermediary ? 'method_61940' : 'getPixel', '(II)I'), call(duck, 'nclskins$rememberUnmodifiedSkinPixels', '([I)V', INVOKEINTERFACE)])) return false
        if (copy.findAll { it instanceof IntInsnNode && it.opcode == BIPUSH }*.operand != [64, 64, 64, 64, 64]
                || copy.findAll { it instanceof IincInsnNode }.collect { [it.var, it.incr] } != [[3, 1], [2, 1]]) return false
        if (copy.count { it.opcode == IASTORE } != 1 || copy.count { it.opcode == NEWARRAY } != 1
                || !copy.any { it instanceof IntInsnNode && it.opcode == SIPUSH && it.operand == 4096 }
                || !copy.any { it instanceof IntInsnNode && it.opcode == NEWARRAY && it.operand == T_INT }) return false
        ClassNode managerNode = classes[manager]
        String registration = 'com/naocraftlab/skins/client/NativeTextureRegistration'
        List getImage = call(dynamicTexture, getPixels, pixels)
        List originalCall = call(operation, 'call', original, INVOKEINTERFACE)
        List forImage = call(registration, 'forImage', "(Ljava/lang/Object;)L${registration};", INVOKESTATIC)
        List current = call(registration, 'isCurrent', '()Z')
        String supplier = 'Ljava/util/function/Supplier;'
        String create = intermediary ? 'method_71142' : 'createTexture'
        String cancellation = 'java/util/concurrent/CancellationException'
        MethodNode createOwned = unique(classes[constructor], 'nclskins$createOwned', "(L${dynamicTexture};${supplier}L${operation};)V")
        if (!wrap(createOwned, "<init>(${supplier}L${image};)V", 'wrapoperation/WrapOperation',
                    [value: 'INVOKE', target: "L${dynamicTexture};${create}(${supplier})V"])
                || !role(createOwned,
                    [ALOAD, INVOKEVIRTUAL, INVOKESTATIC, ASTORE, ALOAD, IFNULL, ALOAD, INVOKEVIRTUAL, IFNE,
                     NEW, DUP, INVOKESPECIAL, ATHROW, ALOAD, ICONST_2, ANEWARRAY, DUP, ICONST_0, ALOAD, AASTORE,
                     DUP, ICONST_1, ALOAD, AASTORE, INVOKEINTERFACE, POP, RETURN],
                    [1, 4, 4, 4, 3, 1, 2], [5: 13, 8: 13],
                    [getImage, forImage, current, call(cancellation, '<init>', '()V', INVOKESPECIAL), originalCall])
                || types(createOwned) != [[NEW, cancellation], [ANEWARRAY, 'java/lang/Object']]) return false
        List isRegistered = call(manager, 'nclskins$isRegistered', pair + 'Z')
        String registrationLambda = 'lambda$nclskins$publishRegisteredSkin$0'
        String releaseLambda = 'lambda$nclskins$publishRegisteredSkin$1'
        String registrationArgs = "(L${operation};L${location};L${texture};)"
        MethodNode wrapRegister = unique(managerNode, 'nclskins$publishRegisteredSkin', "(L${location};L${texture};L${operation};)V")
        if (!wrap(wrapRegister, register) || !role(wrapRegister,
                [ALOAD, INSTANCEOF, IFEQ, ALOAD, CHECKCAST, ASTORE, ALOAD, INVOKEVIRTUAL, INVOKESTATIC, GOTO,
                 ACONST_NULL, ASTORE, ALOAD, IFNONNULL, ALOAD, ICONST_2, ANEWARRAY, DUP, ICONST_0, ALOAD,
                 AASTORE, DUP, ICONST_1, ALOAD, AASTORE, INVOKEINTERFACE, POP, GOTO, ALOAD, ALOAD, ALOAD,
                 ALOAD, INVOKEDYNAMIC, ALOAD, ALOAD, ALOAD, INVOKEDYNAMIC, ALOAD, DUP, INVOKESTATIC, POP,
                 INVOKEDYNAMIC, INVOKEVIRTUAL, ALOAD, INVOKEVIRTUAL, IFNE, RETURN, ALOAD, ALOAD, ALOAD,
                 INVOKEVIRTUAL, RETURN],
                [2, 2, 5, 5, 4, 4, 3, 1, 2, 4, 3, 1, 2, 0, 1, 2, 2, 4, 0, 1, 2],
                [2: 10, 9: 11, 13: 28, 27: 47, 45: 47],
                [getImage, forImage,
                 originalCall, call('java/util/Objects', 'requireNonNull', '(Ljava/lang/Object;)Ljava/lang/Object;', INVOKESTATIC),
                 call(registration, 'acquire', '(Ljava/lang/Runnable;Ljava/lang/Runnable;Ljava/lang/Runnable;)V'),
                 current, call(manager, 'nclskins$publishSkinPixels', pair + 'V')])
                || types(wrapRegister) != [[INSTANCEOF, dynamicTexture], [CHECKCAST, dynamicTexture], [ANEWARRAY, 'java/lang/Object']]
                || !runnables(wrapRegister, [
                    [registrationArgs, new Handle(H_INVOKESTATIC, manager, registrationLambda, registrationArgs + 'V', false)],
                    ["(L${manager};L${location};L${texture};)", new Handle(H_INVOKEVIRTUAL, manager, releaseLambda, pair + 'V', false)],
                    ["(L${texture};)", new Handle(H_INVOKEVIRTUAL, texture, 'close', '()V', false)]
                ])) return false
        MethodNode originalRegistration = unique(managerNode, registrationLambda, registrationArgs + 'V', ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC)
        if (!role(originalRegistration,
                [ALOAD, ICONST_2, ANEWARRAY, DUP, ICONST_0, ALOAD, AASTORE, DUP, ICONST_1, ALOAD, AASTORE, INVOKEINTERFACE, POP, RETURN],
                [0, 1, 2], [:], [originalCall]) || types(originalRegistration) != [[ANEWARRAY, 'java/lang/Object']]) return false
        MethodNode release = unique(managerNode, releaseLambda, pair + 'V', ACC_PRIVATE | ACC_SYNTHETIC)
        if (!role(release, [ALOAD, ALOAD, ALOAD, INVOKEVIRTUAL, IFEQ, ALOAD, CHECKCAST, ALOAD, INVOKEVIRTUAL, RETURN],
                [0, 1, 2, 0, 1], [4: 9], [isRegistered,
                 call(textureManager, intermediary ? 'method_4615' : 'release', "(L${location};)V")])
                || types(release) != [[CHECKCAST, textureManager]]) return false
        MethodNode identity = unique(managerNode, 'nclskins$isRegistered', pair + 'Z', ACC_PUBLIC)
        String byPath = intermediary ? 'field_5286' : 'byPath'
        if (!role(identity, [ALOAD, GETFIELD, ALOAD, INVOKEINTERFACE, ALOAD, IF_ACMPNE, ICONST_1, GOTO, ICONST_0, IRETURN],
                [0, 1, 2], [5: 8, 7: 9], [call('java/util/Map', 'get', '(Ljava/lang/Object;)Ljava/lang/Object;', INVOKEINTERFACE)])
                || fields(identity) != [[GETFIELD, manager, byPath, 'Ljava/util/Map;']]
                || !shadow(managerNode, byPath, 'Ljava/util/Map;')) return false
        MethodNode publish = unique(managerNode, 'nclskins$publishSkinPixels', pair + 'V')
        if (!role(publish,
                [ALOAD, INSTANCEOF, IFEQ, ALOAD, CHECKCAST, ASTORE, ALOAD, ALOAD, ALOAD, INVOKEVIRTUAL, IFNE,
                 RETURN, ALOAD, INVOKEVIRTUAL, ASTORE, ALOAD, IFNONNULL, RETURN, ALOAD, CHECKCAST, INVOKEINTERFACE,
                 ASTORE, ALOAD, IFNONNULL, RETURN, ALOAD, INVOKEVIRTUAL, ASTORE, ALOAD, INVOKEVIRTUAL, LDC,
                 INVOKEVIRTUAL, IFEQ, ALOAD, INVOKESTATIC, GETSTATIC, INVOKEVIRTUAL, CHECKCAST, ASTORE, ALOAD,
                 GETSTATIC, IF_ACMPEQ, ALOAD, GETSTATIC, IF_ACMPEQ, RETURN, ALOAD, ALOAD, ALOAD, INVOKESTATIC, RETURN],
                [2, 2, 3, 0, 1, 2, 3, 4, 4, 4, 5, 5, 1, 6, 1, 6, 7, 7, 7, 6, 5, 2],
                [2: 11, 10: 12, 16: 18, 23: 25, 32: 46, 41: 46, 44: 46],
                [isRegistered, getImage, call(duck, 'nclskins$takeUnmodifiedSkinPixels', '()[I', INVOKEINTERFACE),
                 call(location, 'toString', '()Ljava/lang/String;'),
                 call(location, intermediary ? 'method_12836' : 'getNamespace', '()Ljava/lang/String;'),
                 call('java/lang/String', 'equals', '(Ljava/lang/Object;)Z'),
                 call(lifecycle, 'managedState', '(Ljava/lang/String;)Ljava/util/Optional;', INVOKESTATIC),
                 call('java/util/Optional', 'orElse', '(Ljava/lang/Object;)Ljava/lang/Object;'),
                 call('com/naocraftlab/skins/runtime/CapeProjection', 'skinTextureReady', '(Ljava/lang/String;[ILjava/lang/Object;)V', INVOKESTATIC)])) return false
        if (types(publish) != [[INSTANCEOF, dynamicTexture],
                [CHECKCAST, dynamicTexture], [CHECKCAST, duck], [CHECKCAST, state]]) return false
        if (fields(publish) != [[GETSTATIC, state, 'RETIRED', "L${state};"], [GETSTATIC, state, 'PENDING', "L${state};"],
                [GETSTATIC, state, 'READY', "L${state};"]]) return false
        if (instructions(publish).findAll { it instanceof LdcInsnNode }*.cst != ['nclskins']) return false
        MethodNode store = unique(classes[carrier], 'nclskins$rememberUnmodifiedSkinPixels', '([I)V')
        MethodNode take = unique(classes[carrier], 'nclskins$takeUnmodifiedSkinPixels', '()[I')
        if (!role(store, [ALOAD, ALOAD, PUTFIELD, RETURN], [0, 1], [:], [])
                || fields(store) != [[PUTFIELD, carrier, 'nclskins$unmodifiedSkinPixels', '[I']]
                || !role(take, [ALOAD, GETFIELD, ASTORE, ALOAD, ACONST_NULL, PUTFIELD, ALOAD, ARETURN], [0, 1, 0, 1], [:], [])
                || fields(take) != [[GETFIELD, carrier, 'nclskins$unmodifiedSkinPixels', '[I'], [PUTFIELD, carrier, 'nclskins$unmodifiedSkinPixels', '[I']]) return false
        classes.values().every { ClassNode node ->
            node.methods.every { MethodNode method ->
                !instructions(method).any { it instanceof MethodInsnNode && it.owner == 'com/naocraftlab/skins/runtime/CapeProjection'
                        && it.name == 'skinTextureReady' && !(node.name == manager && method == publish) }
            }
        } && classes[carrier].interfaces.contains(duck)
    }

    private static boolean mixinTarget(ClassNode node, String target) {
        List<AnnotationNode> annotations = (node.invisibleAnnotations ?: []).findAll { it.desc == 'Lorg/spongepowered/asm/mixin/Mixin;' }
        annotations.size() == 1 && values(annotations[0]) == [value: [Type.getObjectType(target)]]
    }

    static boolean shadow(ClassNode node, String name, String descriptor) {
        List<FieldNode> matching = node.fields.findAll { it.name == name }
        if (matching.size() != 1 || matching[0].desc != descriptor || (matching[0].access & ACC_STATIC) != 0) return false
        ['Shadow', 'Final'].every { String kind ->
            List<AnnotationNode> annotations = (matching[0].visibleAnnotations ?: []).findAll { it.desc == "Lorg/spongepowered/asm/mixin/${kind};" }
            annotations.size() == 1 && values(annotations[0]).isEmpty()
        }
    }

    private static MethodNode unique(ClassNode node, String name, String descriptor, Integer access = null) {
        List<MethodNode> methods = node.methods.findAll { it.name == name }
        boolean downloader = node.name.endsWith('/SkinTextureDownloaderProviderMixin')
        boolean carrier = node.name.endsWith('/NativeImageSneakyPixelsMixin')
        boolean staticMethod = downloader && name in ['nclskins$raw', 'nclskins$rememberUnmodifiedSkinPixels']
        int expected = access == null ? (carrier ? ACC_PUBLIC : ACC_PRIVATE) | (staticMethod ? ACC_STATIC : 0) : access
        int kind = ACC_PUBLIC | ACC_PRIVATE | ACC_PROTECTED | ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE | ACC_SYNTHETIC | ACC_BRIDGE
        methods.size() == 1 && methods[0].desc == descriptor && (methods[0].access & kind) == expected ? methods[0] : null
    }

    private static List<AbstractInsnNode> instructions(MethodNode method) {
        method == null ? [] : method.instructions.toArray().findAll { it.opcode >= 0 }
    }

    private static boolean role(MethodNode method, List<Integer> opcodes, List<Integer> variables,
                                Map<Integer, Integer> jumps, List<List> calls) {
        if (method == null || method.tryCatchBlocks) return false
        List<AbstractInsnNode> code = instructions(method)
        Map<Integer, Integer> actualJumps = [:]
        code.eachWithIndex { AbstractInsnNode instruction, int index ->
            if (instruction instanceof JumpInsnNode) {
                AbstractInsnNode target = instruction.label
                while (target != null && target.opcode < 0) target = target.next
                actualJumps[index] = code.indexOf(target)
            }
        }
        code*.opcode == opcodes && code.findAll { it instanceof VarInsnNode }*.var == variables && actualJumps == jumps
                && code.findAll { it instanceof MethodInsnNode }.collect { [it.opcode, it.owner, it.name, it.desc, it.itf] } == calls
    }

    private static List<List> types(MethodNode method) {
        instructions(method).findAll { it instanceof TypeInsnNode }.collect { [it.opcode, it.desc] }
    }

    private static List<List> fields(MethodNode method) {
        instructions(method).findAll { it instanceof FieldInsnNode }.collect { [it.opcode, it.owner, it.name, it.desc] }
    }

    private static boolean runnables(MethodNode method, List<List> expected) {
        Handle metafactory = new Handle(H_INVOKESTATIC, 'java/lang/invoke/LambdaMetafactory', 'metafactory',
                '(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;', false)
        Type voidMethod = Type.getMethodType('()V')
        instructions(method).findAll { it instanceof InvokeDynamicInsnNode }.collect {
            [it.name, it.desc, it.bsm, it.bsmArgs.toList()]
        } == expected.collect { args, implementation ->
            ['run', args + 'Ljava/lang/Runnable;', metafactory, [voidMethod, implementation, voidMethod]]
        }
    }

    private static Map values(AnnotationNode annotation) {
        Map result = [:]
        if (annotation?.values != null) for (int i = 0; i < annotation.values.size(); i += 2) result[annotation.values[i]] = annotation.values[i + 1]
        result
    }

    private static boolean wrap(MethodNode method, String target, String kind = 'wrapmethod/WrapMethod', Map at = null) {
        if (method == null) return false
        List<AnnotationNode> annotations = (method.visibleAnnotations ?: []).findAll { it.desc == "Lcom/llamalad7/mixinextras/injector/${kind};" }
        if (annotations.size() != 1) return false
        Map annotation = values(annotations[0])
        Map expected = [method: [target], require: 1, expect: 1, allow: 1]
        if (at != null) {
            def points = annotation.remove('at')
            if (!(points instanceof List) || points.size() != 1 || !(points[0] instanceof AnnotationNode)
                    || points[0].desc != 'Lorg/spongepowered/asm/mixin/injection/At;' || values(points[0]) != at) return false
        }
        annotation == expected
    }
}
