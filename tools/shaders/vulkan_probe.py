"""Offline, synchronous compute test harness. No Vulkan dependency in the game or exporter."""
from contextlib import ExitStack
import json
from pathlib import Path

import vulkan as vk


class Device(ExitStack):
    """The input must be a trusted local output of ValidateJsonKernels."""
    def __init__(self, folder, adapter, *, catalog=None):
        super().__init__()
        self.folder = Path(folder)
        self.catalog = catalog if catalog is not None else json.loads(
            (self.folder / "runtime-catalog.json").read_text(encoding="utf8"))
        self.bound = {}
        self.pending = False
        self.dispatches = 0
        try:
            self._open(adapter)
        except BaseException:
            self.close()
            raise

    def _open(self, adapter):
        app = vk.VkApplicationInfo(pApplicationName="LumenFX parity", apiVersion=vk.VK_MAKE_VERSION(1, 2, 0))
        instance = vk.vkCreateInstance(vk.VkInstanceCreateInfo(pApplicationInfo=app), None)
        self.callback(vk.vkDestroyInstance, instance, None)
        devices = vk.vkEnumeratePhysicalDevices(instance)
        physical = devices[adapter]
        self.name = vk.vkGetPhysicalDeviceProperties(physical).deviceName
        self.memory = vk.vkGetPhysicalDeviceMemoryProperties(physical)
        family = next(i for i, q in enumerate(vk.vkGetPhysicalDeviceQueueFamilyProperties(physical))
                      if q.queueFlags & vk.VK_QUEUE_COMPUTE_BIT)
        qinfo = vk.VkDeviceQueueCreateInfo(queueFamilyIndex=family, queueCount=1, pQueuePriorities=[1.0])
        self.dev = vk.vkCreateDevice(physical, vk.VkDeviceCreateInfo(pQueueCreateInfos=[qinfo]), None)
        self.callback(vk.vkDestroyDevice, self.dev, None)
        self.queue = vk.vkGetDeviceQueue(self.dev, family, 0)
        pool = vk.vkCreateCommandPool(self.dev, vk.VkCommandPoolCreateInfo(
            flags=vk.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, queueFamilyIndex=family), None)
        self.callback(vk.vkDestroyCommandPool, self.dev, pool, None)
        self.cmd = vk.vkAllocateCommandBuffers(self.dev, vk.VkCommandBufferAllocateInfo(
            commandPool=pool, level=vk.VK_COMMAND_BUFFER_LEVEL_PRIMARY, commandBufferCount=1))[0]

    def buffer(self, data=None, reserve=0):
        b = Buffer(self, bytes(reserve) if data is None else bytes(data))
        self.callback(b.release)
        return b

    def kernel(self, name):
        return Kernel(self, "LumenFXJson" + name)

    def memory_barrier(self):
        if not self.pending:
            raise RuntimeError("Expected a pending dispatch")
        # Complete shader writes before later compute reads and coherent host reads.
        barrier = vk.VkMemoryBarrier(srcAccessMask=vk.VK_ACCESS_SHADER_WRITE_BIT,
            dstAccessMask=vk.VK_ACCESS_SHADER_READ_BIT | vk.VK_ACCESS_SHADER_WRITE_BIT | vk.VK_ACCESS_HOST_READ_BIT)
        vk.vkCmdPipelineBarrier(self.cmd, vk.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            vk.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | vk.VK_PIPELINE_STAGE_HOST_BIT, 0, 1, [barrier], 0, None, 0, None)
        vk.vkEndCommandBuffer(self.cmd)
        submit = vk.VkSubmitInfo(pCommandBuffers=[self.cmd])
        vk.vkQueueSubmit(self.queue, 1, [submit], vk.VK_NULL_HANDLE)
        vk.vkQueueWaitIdle(self.queue)
        self.pending = False
        self.dispatches += 1


class Buffer:
    def __init__(self, device, data):
        self.device = device
        self.size = len(data)
        self.handle = vk.vkCreateBuffer(device.dev, vk.VkBufferCreateInfo(size=self.size,
            usage=vk.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | vk.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
            sharingMode=vk.VK_SHARING_MODE_EXCLUSIVE), None)
        self.memory = self.mapped = None
        try:
            req = vk.vkGetBufferMemoryRequirements(device.dev, self.handle)
            flags = vk.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | vk.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
            idx = next(i for i in range(device.memory.memoryTypeCount) if req.memoryTypeBits & (1 << i)
                       and device.memory.memoryTypes[i].propertyFlags & flags == flags)
            self.memory = vk.vkAllocateMemory(device.dev, vk.VkMemoryAllocateInfo(
                allocationSize=req.size, memoryTypeIndex=idx), None)
            vk.vkBindBufferMemory(device.dev, self.handle, self.memory, 0)
            self.mapped = vk.vkMapMemory(device.dev, self.memory, 0, self.size, 0)
            self.write(data)
        except BaseException:
            self.release()
            raise

    def bind_to_uniform_block(self, index):
        self.device.bound[True, index] = self

    def bind_to_storage_buffer(self, index):
        self.device.bound[False, index] = self

    def write(self, data):
        assert not self.device.pending
        data = bytes(data)
        assert len(data) <= self.size
        self.mapped[:len(data)] = data

    def read(self):
        assert not self.device.pending
        return self.mapped[:]

    def release(self):
        if self.handle is None:
            return
        if self.mapped is not None:
            vk.vkUnmapMemory(self.device.dev, self.memory)
        vk.vkDestroyBuffer(self.device.dev, self.handle, None)
        if self.memory is not None:
            vk.vkFreeMemory(self.device.dev, self.memory, None)
        self.mapped = self.memory = self.handle = None


class Kernel:
    def __init__(self, device, name, *, spirv=None):
        self.device = device
        self.rows = device.catalog["programs"][name]["bindings"]
        dev = device.dev
        code = (device.folder / (name + ".vk.spv")).read_bytes() if spirv is None else spirv
        module = vk.vkCreateShaderModule(dev, vk.VkShaderModuleCreateInfo(codeSize=len(code), pCode=code), None)
        device.callback(vk.vkDestroyShaderModule, dev, module, None)
        self.types = [vk.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER if row["access"] == "UNIFORM"
                      else vk.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER for row in self.rows]
        assert all(row["set"] == 0 for row in self.rows)
        slots = [vk.VkDescriptorSetLayoutBinding(binding=row["vk"], descriptorType=kind,
                 descriptorCount=1, stageFlags=vk.VK_SHADER_STAGE_COMPUTE_BIT)
                 for row, kind in zip(self.rows, self.types)]
        layout = vk.vkCreateDescriptorSetLayout(dev, vk.VkDescriptorSetLayoutCreateInfo(pBindings=slots), None)
        device.callback(vk.vkDestroyDescriptorSetLayout, dev, layout, None)
        sizes = [vk.VkDescriptorPoolSize(type=k, descriptorCount=self.types.count(k)) for k in set(self.types)]
        pool = vk.vkCreateDescriptorPool(dev, vk.VkDescriptorPoolCreateInfo(maxSets=1, pPoolSizes=sizes), None)
        device.callback(vk.vkDestroyDescriptorPool, dev, pool, None)
        self.ds = vk.vkAllocateDescriptorSets(dev, vk.VkDescriptorSetAllocateInfo(
            descriptorPool=pool, pSetLayouts=[layout]))[0]
        self.layout = vk.vkCreatePipelineLayout(dev, vk.VkPipelineLayoutCreateInfo(pSetLayouts=[layout]), None)
        device.callback(vk.vkDestroyPipelineLayout, dev, self.layout, None)
        stage = vk.VkPipelineShaderStageCreateInfo(stage=vk.VK_SHADER_STAGE_COMPUTE_BIT, module=module, pName="main")
        info = vk.VkComputePipelineCreateInfo(stage=stage, layout=self.layout)
        self.pipeline = vk.vkCreateComputePipelines(dev, vk.VK_NULL_HANDLE, 1, [info], None)[0]
        device.callback(vk.vkDestroyPipeline, dev, self.pipeline, None)

    def run(self, group_x):
        ctx = self.device
        assert not ctx.pending
        vk.vkResetCommandBuffer(ctx.cmd, 0)
        writes = []
        for row, kind in zip(self.rows, self.types):
            buf = ctx.bound[row["access"] == "UNIFORM", row["gl"]]
            assert buf.handle is not None
            info = vk.VkDescriptorBufferInfo(buffer=buf.handle, range=buf.size)
            writes.append(vk.VkWriteDescriptorSet(dstSet=self.ds, dstBinding=row["vk"], descriptorType=kind,
                                                   descriptorCount=1, pBufferInfo=[info]))
        vk.vkUpdateDescriptorSets(ctx.dev, len(writes), writes, 0, None)
        vk.vkBeginCommandBuffer(ctx.cmd, vk.VkCommandBufferBeginInfo(flags=vk.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT))
        point = vk.VK_PIPELINE_BIND_POINT_COMPUTE
        vk.vkCmdBindPipeline(ctx.cmd, point, self.pipeline)
        vk.vkCmdBindDescriptorSets(ctx.cmd, point, self.layout, 0, 1, [self.ds], 0, None)
        vk.vkCmdDispatch(ctx.cmd, group_x, 1, 1)
        ctx.pending = True
